import assert from "node:assert/strict";
import { test } from "node:test";
import { InvalidRequest, parseRequest, Unreportable, withLines } from "../src/request.ts";
import { baseRequest, contractValidators, requestBody, scene } from "./fixtures.ts";

const validators = contractValidators();

function invalid(content: Buffer, pattern: RegExp) {
  assert.throws(() => parseRequest(content), (err: unknown) => err instanceof InvalidRequest && err.buildId === "b-1" && pattern.test(err.message), String(pattern));
}

test("the contract's own schema accepts the request the worker accepts", () => {
  assert.ok(validators.requested(baseRequest), JSON.stringify(validators.requested.errors));
  assert.deepEqual(parseRequest(requestBody()), { ...baseRequest, voice: null, voiceSampleKey: null });
});

test("a request that breaks the contract names its build, so it can be answered INVALID_REQUEST", () => {
  invalid(requestBody({ kind: "AUDIO" }), /kind/);
  invalid(requestBody({ language: "fr" }), /language/);
  invalid(requestBody({ scenes: [] }), /scenes/);
  invalid(requestBody({ scenes: Array.from({ length: 41 }, (_, i) => scene({ id: `s${i}` })) }), /more than 40/);
  invalid(requestBody({ scenes: [scene({ kind: "video" as never })] }), /scenes\[0\]\.kind/);
  invalid(requestBody({ scenes: [{ ...scene(), heading: undefined }] }), /heading/);
  invalid(requestBody({ lessonTitle: "x".repeat(201) }), /lessonTitle/);
  invalid(requestBody({ draftVersion: 0 }), /draftVersion/);
  invalid(requestBody({ outputKeys: {} }), /outputKeys\.pdf is missing/);
  invalid(requestBody({ outputKeys: { pdf: "" } }), /outputKeys\.pdf/);
  invalid(requestBody({ outputKeys: undefined }), /outputKeys/);
  invalid(requestBody({ kind: "VIDEO", outputKeys: { video: "v.mp4" } }), /outputKeys\.subtitles is missing for VIDEO/);
});

test("exactly 40 scenes are accepted", () => {
  const scenes = Array.from({ length: 40 }, (_, i) => scene({ id: `s${i}` }));
  assert.equal(parseRequest(requestBody({ scenes })).scenes.length, 40);
});

test("a body nobody can answer is unreportable", () => {
  for (const bad of [Buffer.from("not json"), Buffer.from("[]"), Buffer.from("{}"), requestBody({ buildId: "" })]) {
    assert.throws(() => parseRequest(bad), Unreportable);
  }
});

test("fields the contract does not name never reach the page", () => {
  const parsed = parseRequest(requestBody({ extra: "x", scenes: [{ ...scene(), onclick: "alert(1)", columns: [{ title: "A", items: ["1"], html: "<b>" }] }] }));
  assert.equal("extra" in parsed, false);
  assert.deepEqual(parsed.scenes[0].columns, [{ title: "A", items: ["1"] }]);
  assert.equal("onclick" in parsed.scenes[0], false);
});

test("a scene without lines is read as having none, so the video composition can join them", () => {
  const { lines: _omitted, ...bare } = scene();
  const parsed = parseRequest(requestBody({ scenes: [bare as never] }));
  assert.deepEqual(parsed.scenes[0].lines, []);
});

test("a scene without lines is handed to the video composition with an empty list", () => {
  const { lines: _omitted, ...bare } = scene();
  assert.deepEqual(withLines(bare as never).lines, []);
  assert.deepEqual(withLines(scene()).lines, scene().lines);
});
