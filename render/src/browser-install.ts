import { config } from "./config.js";
import { resolveBrowserExecutable } from "./browser.js";

// Run at image build, so the first job never waits for a 140 MB download.
console.log(await resolveBrowserExecutable(config.browser));
