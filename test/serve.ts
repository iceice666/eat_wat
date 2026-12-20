// Starts the real server on a random port with a throwaway data directory.

import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const ROOT = join(import.meta.dir, "..");

export async function start(demoDir: string, options: { env?: Record<string, string>; seed?: (dataDir: string) => void } = {}) {
  const dataDir = mkdtempSync(join(tmpdir(), "eatwat-test-"));
  options.seed?.(dataDir);
  const port = 20000 + Math.floor(Math.random() * 20000);
  const proc = Bun.spawn([process.execPath, "run", "src/server.ts"], {
    cwd: ROOT,
    env: {
      ...process.env,
      LLU_MOCK: "1",
      DATA_DIR: dataDir,
      DEMO_DIR: demoDir,
      PORT: String(port),
      HOST: "127.0.0.1",
      APP_TOKEN: "",
      ...options.env,
    },
    stdout: "pipe",
    stderr: "inherit",
  });
  await proc.stdout.getReader().read(); // the first output is the "listening" line
  return {
    get: (path: string) => fetch(`http://127.0.0.1:${port}${path}`),
    async stop() {
      proc.kill();
      await proc.exited;
      try {
        rmSync(dataDir, { recursive: true, force: true });
      } catch {} // Windows may still hold the SQLite file for a moment
    },
  };
}
