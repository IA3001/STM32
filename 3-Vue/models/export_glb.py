"""Run from 3-Vue with blender -b models/MK-01.blend --python-exit-code 1 -P models/export_glb.py."""
from pathlib import Path

import bmesh
import bpy

# Only the number panels use markings beyond this depth. Keep the reflective stripes.
# The dashboard supplies each truck's own two digits at runtime.
mesh = bpy.data.objects["DumpPivot · Markings"].data
bm = bmesh.new()
bm.from_mesh(mesh)
digits = [v for v in bm.verts if abs(v.co.y) > 3.17 and 4 < v.co.z < 5.3]
if not digits:
    raise ValueError("Check number plate positions before exporting")
bmesh.ops.delete(bm, geom=digits, context="VERTS")
bm.to_mesh(mesh)
bm.free()

bpy.ops.object.select_all(action="DESELECT")
for obj in bpy.data.collections["MK01"].all_objects:
    obj.select_set(True)
out = Path(__file__).resolve().with_name("MK-01.glb")
result = bpy.ops.export_scene.gltf(
    filepath=str(out), export_format="GLB", use_selection=True,
    export_animations=False, export_yup=True, export_texcoords=False,
)
if "FINISHED" not in result:
    raise RuntimeError(result)
