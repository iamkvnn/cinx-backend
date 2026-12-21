// A live Campus rehearsal. Tokens arrive over stdin and are never written to disk.
import { Client } from "@colyseus/sdk";
import { setTimeout as sleep } from "node:timers/promises";

const rooms = [];
const questions = [
  { question: "len([35, 20, 0, 45]) bằng bao nhiêu?", options: ["3", "4", "100", "45"], answer: 1 },
  { question: "Tổng 180 nghìn cho 6 đơn. Trung bình mỗi đơn là bao nhiêu nghìn?", options: ["30", "32,5", "60", "90"], answer: 0 },
  { question: "max([], default=None) trả về gì?", options: ["0", "[]", "None", "1"], answer: 2 },
];

async function walk(room, pad) {
  const p = room.state.players.get(room.sessionId);
  const x = -13 + (pad < 2 ? 3 : -3);
  const z = -3 + (pad === 0 || pad === 3 ? 3 : -3);
  const startX = p.x, startZ = p.z;
  const steps = Math.ceil(Math.hypot(x - startX, z - startZ) / 0.45);
  for (let i = 1; i <= steps; i++) {
    await sleep(100);
    room.send("move", { x: startX + (x-startX)*i/steps, z: startZ + (z-startZ)*i/steps, ry: 0, sitting: false });
  }
}

async function run({endpoint, zoneId, tokens}) {
  let denied;
  const results = [];
  for (const token of tokens) {
    const client = new Client(endpoint);
    client.auth.token = token;
    const room = await client.joinOrCreate("zone", {zoneId});
    rooms.push(room);
    room.onMessage("quiz:denied", msg => { denied = msg.reason; });
    room.onMessage("quiz:summary", msg => results.push(msg));
    room.onMessage("quiz:result", () => {});
    room.onMessage("*", () => {});
  }
  const [host, ...players] = rooms;
  await sleep(1500);
  if (rooms.some(r => r.roomId !== host.roomId || !r.state.players.get(r.sessionId))) throw Error("Incomplete room");
  if (!["idle", "done"].includes(host.state.quiz.phase)) throw Error("Another game is active");
  host.send("quiz:start", {questions});
  let current = -1;
  const deadline = Date.now() + 100000;
  while (Date.now() < deadline && results.length < players.length) {
    await sleep(200);
    if (denied) throw Error(denied);
    const {phase, index} = host.state.quiz;
    if (phase !== "question" || index === current) continue;
    current = index;
    const answer = questions[index].answer;
    await Promise.all(players.map((room, i) => walk(room, index < 3-i ? answer : (answer+1)%4)));
  }
  if (results.length !== players.length || !results[0]?.podium?.length) throw Error("Missing quiz results or leaderboard");
  console.table(results[0].podium.map(({name,score}) => ({name,score})));
}

if (process.argv.includes("--check")) {
  if (questions.some(q => q.options.length !== 4 || !q.options[q.answer])) throw Error("Invalid question");
  console.log("Campus SDK and questions ready");
} else {
  let input = "";
  for await (const chunk of process.stdin) input += chunk;
  try { await run(JSON.parse(input)); }
  finally { await Promise.allSettled(rooms.map(room => room.leave())); }
}
