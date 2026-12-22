// Makes the two board models of /inside small enough for a phone: public/models/nova-core.glb and video-card.glb.
// KiCad's export has a mesh per face (about 21,000 for both boards), which is a draw call each in every frame.
// Here each part that inside.js can point at (the keys in its HOT list) becomes one mesh per material, all other
// parts together one mesh per material, and the result is welded, quantized and meshopt-compressed.
// A part's name (its reference on the board, like U201) is kept only for the parts inside.js needs.
// Usage (from site/): node tools/build-boards.mjs <kicad nova-core.glb> <kicad video-card.glb>
// Needs @gltf-transform/core, /extensions, /functions and meshoptimizer in tools/.cache (see build-model.mjs).
import { createRequire } from "node:module";
import { readFileSync, statSync } from "node:fs";
import { fileURLToPath } from "node:url";
const require = createRequire(new URL("./.cache/package.json", import.meta.url));
const { NodeIO } = require("@gltf-transform/core");
const { ALL_EXTENSIONS } = require("@gltf-transform/extensions");
const { dedup, weld, prune, quantize, meshopt, reorder, joinPrimitives, transformPrimitive } = require("@gltf-transform/functions");
const { MeshoptEncoder, MeshoptDecoder } = require("meshoptimizer");

const [core, card] = process.argv.slice(2);
if (!core || !card) {
  console.error("usage: node tools/build-boards.mjs <kicad nova-core.glb> <kicad video-card.glb>");
  process.exit(1);
}
const inside = readFileSync(new URL("../public/js/inside.js", import.meta.url), "utf8");
const keys = [...inside.slice(inside.indexOf("const HOT=["), inside.indexOf("const keyToHot")).matchAll(/keys:\[([^\]]*)\]/g)].flatMap((m) => [...m[1].matchAll(/'([^']+)'/g)].map((k) => k[1]));

await Promise.all([MeshoptEncoder.ready, MeshoptDecoder.ready]);
const io = new NodeIO().registerExtensions(ALL_EXTENSIONS).registerDependencies({ "meshopt.encoder": MeshoptEncoder, "meshopt.decoder": MeshoptDecoder });

for (const [src, pref, name] of [[core, "c:", "nova-core.glb"], [card, "v:", "video-card.glb"]]) {
  const doc = await io.read(src);
  const root = doc.getRoot();
  await doc.transform(dedup()); // equal materials become one
  const hot = new Set(keys.filter((k) => k.startsWith(pref)).map((k) => k.slice(2)));
  // part name ("" for all the others) -> material -> its primitives, moved to where the part sits
  const parts = new Map();
  const visit = (node, part) => {
    const own = hot.has(node.getName()) ? node.getName() : part;
    for (const prim of node.getMesh()?.listPrimitives() ?? []) {
      const p = prim.clone();
      for (const sem of p.listSemantics()) p.setAttribute(sem, p.getAttribute(sem).clone());
      if (p.getIndices()) p.setIndices(p.getIndices().clone());
      transformPrimitive(p, node.getWorldMatrix());
      if (!parts.has(own)) parts.set(own, new Map());
      const byMaterial = parts.get(own);
      if (!byMaterial.has(p.getMaterial())) byMaterial.set(p.getMaterial(), []);
      byMaterial.get(p.getMaterial()).push(p);
    }
    for (const child of node.listChildren()) visit(child, own);
  };
  const scene = root.getDefaultScene() ?? root.listScenes()[0];
  for (const node of scene.listChildren()) visit(node, "");
  const missing = [...hot].filter((ref) => !parts.has(ref));

  const old = [...root.listNodes(), ...root.listMeshes()];
  let meshes = 0;
  for (const [part, byMaterial] of parts) {
    const mesh = doc.createMesh(part);
    for (const prims of byMaterial.values()) {
      mesh.addPrimitive(prims.length > 1 ? joinPrimitives(prims) : prims[0]);
      meshes++;
    }
    scene.addChild(doc.createNode(part).setMesh(mesh));
  }
  for (const o of old) o.dispose();
  await doc.transform(
    prune(),
    weld(),
    reorder({ encoder: MeshoptEncoder }),
    quantize({ quantizePosition: 14, quantizeNormal: 8 }),
    meshopt({ encoder: MeshoptEncoder, level: "high" }),
  );
  const out = fileURLToPath(new URL(`../public/models/${name}`, import.meta.url));
  await io.write(out, doc);
  console.log(`${name}: ${parts.size} parts, ${meshes} meshes, ${statSync(src).size} -> ${statSync(out).size} bytes`);
  // The SIM slots, the nRF9151 and the screen connectors have no KiCad model: inside.js draws those itself (drawn()).
  if (missing.length) console.log(`  not in the KiCad model, so inside.js must draw them: ${missing.join(", ")}`);
}
