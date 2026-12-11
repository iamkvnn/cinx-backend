import { drizzle } from "drizzle-orm/mysql2";
import mysql from "mysql2/promise";
import { config } from "../config.js";
import * as schema from "./schema.js";

export const pool = mysql.createPool({ ...config.db, connectionLimit: 10, timezone: "Z" });
export const db = drizzle(pool, { schema, mode: "default" });
