/** Write the lock profiles to out/: `npm run profiles`. */
import { mkdirSync, writeFileSync } from "node:fs";
import { BASE_APPS } from "../src/config.ts";
import { allowlistProfile, floorProfile } from "../src/profile.ts";

mkdirSync("out", { recursive: true });
const files = {
  "1-floor-trial.mobileconfig": floorProfile({ locked: false }),
  "2-floor-locked.mobileconfig": floorProfile({ locked: true }),
  "allowlist.mobileconfig": allowlistProfile(BASE_APPS),
};
for (const [name, xml] of Object.entries(files)) {
  writeFileSync(`out/${name}`, xml);
  console.log(`out/${name}`);
}
