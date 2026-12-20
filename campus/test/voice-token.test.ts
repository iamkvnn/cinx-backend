import assert from "node:assert/strict";
import { test } from "node:test";
import { decodeJwt } from "jose";
import { config } from "../src/config.ts";
import { voiceEnabled, voiceRoomOf, voiceToken } from "../src/voice.ts";

const KEYS = { apiKey: "devkey", apiSecret: "devsecret-devsecret-devsecret-32" };

/** Sets the LiveKit config for one test and puts the old values back afterwards. */
async function withVoice(url: string, run: () => Promise<void> | void) {
  const saved = { ...config.voice };
  Object.assign(config.voice, { url, ...KEYS });
  try {
    await run();
  } finally {
    Object.assign(config.voice, saved);
  }
}

test("TC-CMP-07-01 voice is off without a LiveKit url, and a token lasts one hour into the campus room's LiveKit room", async () => {
  await withVoice("", () => assert.equal(voiceEnabled(), false));
  await withVoice("wss://livekit.flow.test", async () => {
    assert.equal(voiceEnabled(), true);
    const { url, token } = await voiceToken(voiceRoomOf("r1"), "u-learner", { userId: "u-learner", name: "Minh Anh" }, true);
    assert.equal(url, "wss://livekit.flow.test");
    const claims = decodeJwt(token) as Record<string, any>;
    assert.equal(claims.sub, "u-learner");
    const left = claims.exp - Math.floor(Date.now() / 1000);
    assert.ok(left > 3590 && left <= 3600);
    assert.equal(claims.video.room, "campus-r1");
    assert.equal(claims.video.roomJoin, true);
    assert.equal(claims.video.canSubscribe, true);
    assert.equal(claims.video.canPublishData, false);
  });
});

test("TC-CMP-07-03 a muted player's token cannot publish, so the microphone stays off until the host lifts the mute", async () => {
  await withVoice("wss://livekit.flow.test", async () => {
    const { token } = await voiceToken(voiceRoomOf("r1"), "u-learner", { userId: "u-learner", name: "Minh Anh" }, false);
    const claims = decodeJwt(token) as Record<string, any>;
    assert.equal(claims.video.canPublish, false);
  });
});
