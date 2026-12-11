import type { AuthContext } from "@colyseus/core";
import { verifyToken } from "../auth.js";
import { config } from "../config.js";
import { PLAZA_BOUNDS } from "./rules.js";
import { PlazaState } from "./schema.js";
import { WalkRoom } from "./WalkRoom.js";

const usedChannels = new Set<number>();

function takeChannel() {
  let n = 1;
  while (usedChannels.has(n)) n++;
  usedChannels.add(n);
  return n;
}

/**
 * The shared Plaza: any signed-in user. Matchmaking fills one instance up to the capacity, then opens the next, so each
 * instance is a channel (#1, #2, …). Each client receives only the players within about 30 m of it.
 */
export class PlazaRoom extends WalkRoom<PlazaState, { channel: number }> {
  maxClients = config.plaza.capacity;
  state = new PlazaState();
  protected readonly bounds = PLAZA_BOUNDS;
  protected readonly interestManaged = true;
  protected readonly publicSessions = false;

  static async onAuth(token: string, _options: unknown, _context: AuthContext) {
    return verifyToken(token);
  }

  async onCreate() {
    this.state.channel = takeChannel();
    await this.setMetadata({ channel: this.state.channel });
    this.setUpWalking();
  }

  protected spawn() {
    const a = Math.random() * Math.PI * 2;
    return { x: Math.sin(a) * 2.5, z: 12.5 + Math.cos(a) * 1.5, ry: Math.PI };
  }

  protected label() {
    return `plaza#${this.state.channel}`;
  }

  onDispose() {
    usedChannels.delete(this.state.channel);
  }
}
