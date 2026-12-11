import { migrate } from "drizzle-orm/mysql2/migrator";
import { fileURLToPath } from "node:url";
import { db, pool } from "./client.js";

/** Applies the SQL files in `drizzle/` that are not yet recorded; also run by the server before it listens. */
export async function runMigrations() {
  await migrate(db, { migrationsFolder: fileURLToPath(new URL("../../drizzle", import.meta.url)) });
}

if (import.meta.url === `file://${process.argv[1]}`) {
  await runMigrations();
  await pool.end();
}
