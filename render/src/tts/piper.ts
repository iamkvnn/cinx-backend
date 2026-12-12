import { spawn } from "node:child_process";

export interface PiperRun {
  binary: string;
  /** Path of the voice `.onnx`; Piper reads `<model>.json` beside it. */
  model: string;
  text: string;
  wavPath: string;
  timeoutMs?: number;
}

/**
 * Runs `piper` as a child process (it is GPL-3.0, so it is never linked): the sentence goes in on stdin, one line, and the
 * WAV is written to `wavPath`.
 */
export function runPiper({ binary, model, text, wavPath, timeoutMs = 60_000 }: PiperRun): Promise<void> {
  return new Promise<void>((resolve, reject) => {
    const child = spawn(binary, ["--model", model, "--output_file", wavPath], { stdio: ["pipe", "ignore", "pipe"] });
    let stderr = "";
    const timer = setTimeout(() => {
      child.kill("SIGKILL");
      reject(new Error(`piper did not finish within ${timeoutMs} ms`));
    }, timeoutMs);
    child.stderr.on("data", (chunk: Buffer) => {
      stderr = (stderr + chunk.toString("utf8")).slice(-500);
    });
    child.on("error", (err: NodeJS.ErrnoException) => {
      clearTimeout(timer);
      reject(new Error(err.code === "ENOENT" ? `piper is not installed at ${binary}` : `piper could not start: ${err.message}`));
    });
    child.on("close", (code) => {
      clearTimeout(timer);
      if (code === 0) resolve();
      else reject(new Error(`piper exited with ${code}: ${stderr.trim().slice(-200)}`));
    });
    child.stdin.on("error", () => undefined);
    child.stdin.end(`${text.replace(/\s+/g, " ").trim()}\n`);
  });
}
