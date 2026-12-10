import assert from "node:assert/strict";
import { test } from "node:test";
import type Docker from "dockerode";
import { DockerodeLab, LAB_INFRA_LABEL, MACHINE_NET_PREFIX } from "../src/labdocker.ts";
import { MACHINE_NET_LABEL, type MachineSpec } from "../src/labmachine.ts";
import { testConfig } from "./fixtures.ts";

type Net = { Name: string; Id: string; Internal: boolean; Labels: Record<string, string>; IPAM: { Config: { Subnet: string }[] } };

/** Just enough of the Docker API to watch what the lab does with networks, the proxy and the machine containers. */
function fakeDocker() {
  const calls: string[] = [];
  const networks = new Map<string, Net>();
  const containers = new Map<string, { Id: string; Names: string[]; Labels: Record<string, string>; networks: string[] }>();
  const proxy = { networks: new Set<string>(["cinx-lab-egress"]) };
  const failStart = { on: false };
  const docker: Record<string, any> = {
    listNetworks: async (opts?: { filters?: { label?: string[]; name?: string[] } }) => {
      const label = opts?.filters?.label?.[0];
      const name = opts?.filters?.name?.[0];
      return [...networks.values()].filter((n) => (!label || label in n.Labels) && (!name || n.Name.includes(name)));
    },
    createNetwork: async (o: { Name: string; Internal: boolean; Labels: Record<string, string>; IPAM: { Config: { Subnet: string }[] } }) => {
      calls.push(`network.create ${o.Name}`);
      networks.set(o.Name, { Name: o.Name, Id: o.Name, Internal: o.Internal, Labels: o.Labels, IPAM: o.IPAM });
      await new Promise((r) => setImmediate(r));
    },
    getNetwork: (name: string) => ({
      connect: async (o: { Container: string; EndpointConfig: { Aliases: string[] } }) => {
        calls.push(`network.connect ${name} ${o.Container} ${o.EndpointConfig.Aliases.join(",")}`);
        proxy.networks.add(name);
      },
      disconnect: async (o: { Container: string; Force: boolean }) => {
        calls.push(`network.disconnect ${name} ${o.Container} force=${o.Force}`);
        proxy.networks.delete(name);
      },
      remove: async () => {
        calls.push(`network.remove ${name}`);
        networks.delete(name);
      },
    }),
    createContainer: async (o: { name: string; Labels: Record<string, string>; HostConfig: { NetworkMode: string } }) => {
      calls.push(`container.create ${o.name} on ${o.HostConfig.NetworkMode}`);
      const Id = `id-${o.name}`;
      containers.set(Id, { Id, Names: [`/${o.name}`], Labels: o.Labels, networks: [o.HostConfig.NetworkMode] });
      return {
        id: Id,
        start: async () => {
          if (failStart.on) throw new Error("cannot start");
        },
        inspect: () => docker.getContainer(Id).inspect(),
        remove: async () => {
          calls.push(`container.remove ${Id}`);
          containers.delete(Id);
        },
      };
    },
    listContainers: async () => [...containers.values()],
    getContainer: (id: string) => ({
      inspect: async () => {
        if (id === "lab-proxy") {
          return {
            State: { Running: true },
            Config: { Env: ["LAB_POOL=10.213.0.0/16"], Image: "cinx-lab-proxy:1" },
            Image: "img1",
            NetworkSettings: { Networks: Object.fromEntries([...proxy.networks].map((n) => [n, {}])), Ports: { "3129/tcp": [{ HostPort: "3129" }] } },
          };
        }
        const c = containers.get(id);
        if (!c) throw Object.assign(new Error("No such container"), { statusCode: 404 });
        return { NetworkSettings: { Networks: Object.fromEntries(c.networks.map((n) => [n, { IPAddress: "10.213.0.2" }])) } };
      },
      remove: async () => {
        calls.push(`container.remove ${id}`);
        containers.delete(id);
      },
    }),
    getImage: () => ({ inspect: async () => ({ Id: "img1" }) }),
  };
  return { docker: docker as unknown as Docker, calls, networks, containers, proxy, failStart };
}

const spec = (name: string): MachineSpec => ({ image: "i", name, hostname: "lab-x", workDir: "/w", containerRuntime: "runc", cpus: 1, memoryMb: 64, diskMb: 64, pidsLimit: 64, labels: { "cinx.runner": "1" }, env: [] });
const lab = (f: ReturnType<typeof fakeDocker>) => new DockerodeLab(f.docker, testConfig, () => undefined);
const machineNets = (f: ReturnType<typeof fakeDocker>) => [...f.networks.values()].filter((n) => n.Name.startsWith(MACHINE_NET_PREFIX));

test("a machine gets its own internal, labelled network from the pool; the proxy joins it as lab-proxy before the machine starts", async () => {
  const f = fakeDocker();
  f.networks.set("other", { Name: "other", Id: "b", Internal: false, Labels: {}, IPAM: { Config: [{ Subnet: "10.213.0.0/17" }] } });
  const machine = await lab(f).createMachine(spec("cinx-lab-a"));
  const [net] = machineNets(f);
  assert.equal(net.Internal, true);
  assert.deepEqual(net.Labels, { [LAB_INFRA_LABEL]: "1", [MACHINE_NET_LABEL]: "cinx-lab-a" });
  const subnet = net.IPAM.Config[0].Subnet;
  assert.match(subnet, /^10\.213\.(1[2-9]\d|2\d\d)\.\d+\/28$/, `${subnet} avoids the network already using the lower half of the pool`);
  assert.deepEqual(f.calls.filter((c) => !c.startsWith("network.create")), [`network.connect ${net.Name} lab-proxy lab-proxy`, `container.create cinx-lab-a on ${net.Name}`]);
  assert.equal(await machine.address(), "10.213.0.2");

  await machine.remove();
  assert.deepEqual(f.calls.slice(-3), [`container.remove ${machine.id}`, `network.disconnect ${net.Name} lab-proxy force=true`, `network.remove ${net.Name}`], "container first, then the proxy leaves, then the network goes");
  assert.equal(machineNets(f).length, 0);
});

test("machines starting together get different networks, one each", async () => {
  const f = fakeDocker();
  const l = lab(f);
  await Promise.all(["a", "b", "c", "d"].map((n) => l.createMachine(spec(`cinx-lab-${n}`))));
  const subnets = machineNets(f).map((n) => n.IPAM.Config[0].Subnet);
  assert.equal(subnets.length, 4);
  assert.equal(new Set(subnets).size, 4);
  assert.equal(new Set([...f.containers.values()].map((c) => c.networks[0])).size, 4, "each machine is alone on its network");
});

test("a machine that does not start leaves no network behind", async () => {
  const f = fakeDocker();
  f.failStart.on = true;
  await assert.rejects(() => lab(f).createMachine(spec("cinx-lab-bad")), /cannot start/);
  assert.equal(f.networks.size, 0);
  assert.equal(f.containers.size, 0);
  assert.ok(f.calls.some((c) => c.startsWith("network.disconnect")));
});

test("the sweep removes machine networks with no machine, and leaves a live machine's and the egress network", async () => {
  const f = fakeDocker();
  const l = lab(f);
  await l.createMachine(spec("cinx-lab-live"));
  const orphan = (name: string, owner: string) => f.networks.set(name, { Name: name, Id: name, Internal: true, Labels: { [LAB_INFRA_LABEL]: "1", [MACHINE_NET_LABEL]: owner }, IPAM: { Config: [] } });
  orphan(`${MACHINE_NET_PREFIX}orphan1`, "cinx-lab-gone");
  orphan(`${MACHINE_NET_PREFIX}orphan2`, "cinx-lab-check-x");
  f.networks.set("cinx-lab-egress", { Name: "cinx-lab-egress", Id: "e", Internal: false, Labels: { [LAB_INFRA_LABEL]: "1" }, IPAM: { Config: [] } });
  assert.equal(await l.sweepNetworks(), 2);
  assert.equal(machineNets(f).length, 1, "only the live machine's network is left");
  assert.ok(f.networks.has("cinx-lab-egress"), "the egress network has no machine label and is never swept");
  assert.equal(await l.sweepNetworks(), 0);
});

test("ensureInfra puts a recreated proxy back on the networks of machines that still run, and does nothing when it is all there", async () => {
  const f = fakeDocker();
  const l = lab(f);
  f.networks.set("cinx-lab-egress", { Name: "cinx-lab-egress", Id: "e", Internal: false, Labels: {}, IPAM: { Config: [] } });
  await l.createMachine(spec("cinx-lab-live"));
  const [net] = machineNets(f);
  f.proxy.networks.delete(net.Name);
  f.calls.length = 0;
  await l.ensureInfra();
  assert.deepEqual(f.calls, [`network.connect ${net.Name} lab-proxy lab-proxy`]);
  f.calls.length = 0;
  await l.ensureInfra();
  assert.deepEqual(f.calls, []);
});

test("a pool that is not an IPv4 CIDR stops the lab before it touches Docker", async () => {
  const f = fakeDocker();
  const bad = new DockerodeLab(f.docker, { ...testConfig, lab: { ...testConfig.lab, pool: "nonsense" } }, () => undefined);
  await assert.rejects(() => bad.ensureInfra(), /RUNNER_LAB_POOL/);
  await assert.rejects(() => bad.createMachine(spec("cinx-lab-z")), /RUNNER_LAB_POOL/);
  assert.deepEqual(f.calls, []);
});
