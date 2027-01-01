// Builds Sally's screens into the Android app: node phone/web/build.mjs [folder]
// Uses the packages in web/node_modules, so run "npm ci" in web first.
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const web = resolve(here, "../../web");
const load = (name) =>
  import(pathToFileURL(createRequire(resolve(web, "package.json")).resolve(name)));
const { build } = await load("vite");
const react = (await load("@vitejs/plugin-react")).default;

// The licences of what goes into the app travel with it, under About Sally.
const read = (path) => readFileSync(resolve(web, path), "utf8");
const licences = [
  ...["react", "react-dom", "scheduler", "lucide-react", "@fontsource/barlow", "@fontsource/barlow-semi-condensed"]
    .map((name) => [name, read(`node_modules/${name}/LICENSE`)]),
  ["Mika", readFileSync(resolve(here, "../licences/mika.txt"), "utf8")],
  ...[["Supertonic", "supertonic"], ["ONNX Runtime", "onnxruntime"], ["jsoup", "jsoup"]]
    .map(([name, file]) => [name, readFileSync(resolve(here, `../licences/${file}.txt`), "utf8")]),
  ...["emoji", "models"].map((name) => JSON.parse(read(`src/${name}.json`))).map(({ from, licence }) => [from, licence]),
].map(([name, text]) => `${name}\n\n${text.trim()}`).join("\n\n\n");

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
  define: { __LICENCES__: JSON.stringify(licences), __CONTACT__: readFileSync(resolve(here, "../contact.json"), "utf8"), __NOTES__: readFileSync(resolve(here, "../release/notes.json"), "utf8") },
  build: {
    outDir: resolve(process.argv[2] || resolve(here, "../android/app/src/main/assets/web")),
    emptyOutDir: true,
    modulePreload: { polyfill: false },
  },
});
