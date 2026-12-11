import { defineRoom, defineServer } from "@colyseus/core";
import { WebSocketTransport } from "@colyseus/ws-transport";
import { campusApi } from "./api.js";
import { startClubSweep, stopClubSweep } from "./clubs.js";
import { config } from "./config.js";
import { startReminderTimer, stopReminderTimer } from "./events.js";
import { pool } from "./db/client.js";
import { runMigrations } from "./db/migrate.js";
import { startRelay, stopRelay } from "./relay.js";
import { ClubRoom } from "./rooms/ClubRoom.js";
import { PlazaRoom } from "./rooms/PlazaRoom.js";
import { ZoneRoom } from "./rooms/ZoneRoom.js";

/**
 * The campus realtime service: Colyseus rooms behind the gateway at `/campus/**`. The gateway lets the path through
 * unauthenticated, like `/ws/**`; each room checks the access token itself when a seat is requested.
 */
const server = defineServer({
  rooms: {
    plaza: defineRoom(PlazaRoom),
    // one room per zone: the zoneId option picks it
    zone: defineRoom(ZoneRoom).filterBy(["zoneId"]),
    // one room per learner club: the clubId option picks it
    club: defineRoom(ClubRoom).filterBy(["clubId"]),
  },
  transport: new WebSocketTransport({ pingInterval: 5000, pingMaxRetries: 3 }),
  greet: false,
  beforeListen: async () => {
    await runMigrations();
    startRelay();
    startClubSweep();
    startReminderTimer();
  },
  express(app) {
    app.get("/health", (_req, res) => {
      res.json({ status: "UP" });
    });
    app.use("/api/v1/campus", campusApi());
  },
});

server.onShutdown(async () => {
  await stopRelay();
  stopClubSweep();
  stopReminderTimer();
  await pool.end();
});
await server.listen(config.port);
console.log(`campus listening on :${config.port}`);
