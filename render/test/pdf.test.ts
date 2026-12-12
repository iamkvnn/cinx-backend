import assert from "node:assert/strict";
import { test } from "node:test";
import { countPages } from "../src/pdf.ts";

test("pages are counted from /Type /Page, not the /Pages tree", () => {
  const pdf = Buffer.from("<</Type /Pages /Count 2 /Kids [3 0 R 4 0 R]>> <</Type /Page /Parent 2 0 R>> <</Type/Page /Parent 2 0 R>>");
  assert.equal(countPages(pdf), 2);
  assert.equal(countPages(Buffer.from("not a pdf")), 0);
});
