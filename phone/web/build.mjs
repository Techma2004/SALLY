// Builds Sally's screens into the Android app: node phone/web/build.mjs [folder]
// Uses the packages in web/node_modules, so run "npm ci" in web first.
import { createRequire } from "node:module";
import { dirname, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const web = resolve(here, "../../web");
const load = (name) =>
  import(pathToFileURL(createRequire(resolve(web, "package.json")).resolve(name)));
const { build } = await load("vite");
const react = (await load("@vitejs/plugin-react")).default;

await build({
  root: here,
  configFile: false,
  base: "./",
  plugins: [react()],
  resolve: {
    alias: {
      "@sally": resolve(web, "src"),
      "react-dom": resolve(web, "node_modules/react-dom"),
      react: resolve(web, "node_modules/react"),
    },
  },
  // The emoji list as text is quicker to start with than as code.
  json: { stringify: true },
  build: {
    outDir: resolve(process.argv[2] || resolve(here, "../android/app/src/main/assets/web")),
    emptyOutDir: true,
    modulePreload: { polyfill: false },
  },
});
