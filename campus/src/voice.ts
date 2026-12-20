import { AccessToken, RoomServiceClient, TrackSource, TrackType } from "livekit-server-sdk";
import { config } from "./config.js";

/** Whether voice is configured; without it rooms answer `voice:join` with `voice:unavailable`. */
export const voiceEnabled = () => !!(config.voice.url && config.voice.apiKey && config.voice.apiSecret);

let service: RoomServiceClient | null = null;
const rooms = () => (service ??= new RoomServiceClient(config.voice.apiUrl, config.voice.apiKey, config.voice.apiSecret));

/** The LiveKit room of a campus room: one each, so the room is the boundary nobody can listen across. */
export const voiceRoomOf = (roomId: string) => `campus-${roomId}`;

/**
 * A one-hour token into that one LiveKit room: microphone only, no data channel. Subscriptions are the server's to set
 * (`updateSubscriptions`); `canPublish` is false while the host has muted the player.
 */
export async function voiceToken(room: string, identity: string, who: { userId: string; name: string }, canPublish: boolean) {
  // the account id rides along so a listener's own mute and block lists apply to people it cannot see
  const at = new AccessToken(config.voice.apiKey, config.voice.apiSecret, { identity, name: who.name, metadata: who.userId, ttl: "1h" });
  at.addGrant({ roomJoin: true, room, canPublish, canPublishSources: [TrackSource.MICROPHONE], canSubscribe: true, canPublishData: false });
  // the client fades a speaker's volume out to the same distance the server hears at
  return { url: config.voice.url, token: await at.toJwt(), earshot: config.hearing.earshot };
}

/** The sid of the participant's microphone track as LiveKit holds it, never as the client says; null when none. */
export async function micTrackOf(room: string, identity: string): Promise<string | null> {
  const p = await rooms().getParticipant(room, identity);
  return p.tracks.find((t) => t.type === TrackType.AUDIO && t.source === TrackSource.MICROPHONE)?.sid ?? null;
}

export async function setSubscriptions(room: string, identity: string, add: string[], drop: string[]) {
  await Promise.all([
    add.length ? rooms().updateSubscriptions(room, identity, add, true) : undefined,
    drop.length ? rooms().updateSubscriptions(room, identity, drop, false) : undefined,
  ]);
}

/** Revokes or restores publishing; revoking also unpublishes the microphone, and the client cannot undo it. */
export async function setCanPublish(room: string, identity: string, canPublish: boolean) {
  await rooms().updateParticipant(room, identity, {
    permission: { canPublish, canSubscribe: true, canPublishData: false, canPublishSources: [TrackSource.MICROPHONE] },
  });
}

/** Takes the participant out of the LiveKit room; one that never joined is not an error. */
export async function dropVoice(room: string, identity: string) {
  await rooms().removeParticipant(room, identity).catch(() => undefined);
}
