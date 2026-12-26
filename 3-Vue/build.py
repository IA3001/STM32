"""Blender 4.3: blender -b -t 4 -P build.py"""
import bpy as b, os,json,math,random
from math import *
from mathutils import Vector
os.chdir(os.path.join(os.path.dirname(os.path.abspath(__file__)),'web','models'))
random.seed(47)
b.ops.wm.read_factory_settings(use_empty=True)
M={}
def paint(o,c,n):
 if c not in M:
  m=M[c]=b.data.materials.new(c)
  m.diffuse_color=[(int(c[i:i+2],16)/255)**2.2 for i in (0,2,4)]+[1]
 o.data.materials.append(M[c]);o.name=n
 return o
def box(x,z,h,w,d,a,c,n='Block',angle=0):
 b.ops.mesh.primitive_cube_add(size=1,location=(x,-z,h))
 o=b.context.object;o.scale=(w,d,a);o.rotation_euler.z=-angle
 return paint(o,c,n)
def cyl(x,z,h,r,a,c,n='Tower',wheel=False):
 b.ops.mesh.primitive_cylinder_add(vertices=16,radius=r,depth=a,location=(x,-z,h))
 o=b.context.object
 if wheel:o.rotation_euler.x=pi/2
 return paint(o,c,n)
def beam(p,q,w,d,c):
 a,v=[Vector((x,-z,y)) for x,z,y in (p,q)]
 o=box(0,0,0,w,d,(a-v).length,c,'Arm')
 o.location=(a+v)/2;o.rotation_euler=(v-a).to_track_quat('Z','Y').to_euler()
def export(n):
 b.ops.wm.obj_export(filepath=os.path.abspath(n+'.obj'))
 b.ops.export_scene.gltf(filepath=os.path.abspath(n+'.glb'))
 b.ops.wm.save_as_mainfile(filepath=os.path.abspath(n+'.blend'))
 b.ops.object.select_all(action='SELECT');b.ops.object.delete()
gold='ffae22'; ink='182434';glass='214957';white='deebee';teal='18bbac'
box(0,0,1.05,5,2.4,.62,ink,'Frame')
for x in [-1.6,1.6]:
 for z in [-1.25,1.25]:
  cyl(x,z,.78,.78,.6,'101826','Wheel',True);cyl(x,z*1.25,.78,.42,.08,gold,'Hub',True)
box(1.7,0,1.72,1.8,2.8,.78,gold,'Engine')
box(1.63,0,2.58,1.55,2.35,1,glass,'Cab')
box(1.63,0,3.14,1.8,2.68,.18,gold,'Roof')
box(2.62,0,1.65,.1,1.4,.6,ink,'Grille')
for s in [-1,1]:
 box(2.64,s*1.05,1.83,.1,.51,.31,'fffbd8','Lamp')
 box(2.35,s*1.18,2.55,.14,.12,1,gold)
 box(-1,s*1.45,2.21,3.64,.18,1.39,gold,'Bed')
 for x in [-2.4,-1.5,-.6,.3]:box(x,s*1.56,2.21,.14,.1,1.27,'ffd768','Bed')
box(-1,0,1.55,3.65,3,.25,gold,'Bed')
box(.72,0,2.43,.2,3,1.72,gold,'Bed')
box(-2.77,0,2.08,.2,3,1,gold,'Bed')
export('truck')
data=json.load(open('../mine-map.json'))
def ring(w,d,h,y,c,noise):
 v=[];f=[];N=44
 for layer in (0,1):
  for i in range(N):
   a=2*pi*i/N;k=noise[i]*(1-.036*layer)
   v.append((w*k*copysign(abs(cos(a))**.61,cos(a)),d*k*copysign(abs(sin(a))**.61,sin(a)),y+h*layer))
 for i in range(N):
  j=(i+1)%N;f.append((i,j,N+j,N+i))
 f.extend([tuple(range(N,2*N)),tuple(reversed(range(N)))])
 m=b.data.meshes.new('Rock');m.from_pydata(v,[],f)
 o=b.data.objects.new('Rock',m);b.context.collection.objects.link(o);paint(o,c,'Bench')
noise=[random.uniform(.96,1.05) for _ in range(44)]
for i,c in enumerate(['233546','33485b','45596b','546979','657983']):
 ring(54-i*2.35,36-i*2.2,1.52,-7.52+1.5*i,c,noise)
for x,z,w,d,a in [(-18,-24,18,6,6),(9,-25,14,6,5),(40,-14,7,10,7),(1,-3,6,3,2),(-39,14,5,6,3)]:
 for j in range(3):
  b.ops.mesh.primitive_cylinder_add(vertices=10,radius=1,depth=a/3,location=(x,-z,a*(j+.5)/3))
  o=b.context.object;o.scale=(w*(1-j*.2),d*(1-j*.2),1);paint(o,['455666','566c80','82919b'][j],'Ridge')
for s,t,sec,via in data['roads']:
 pts=[data['nodes'][s],*via,data['nodes'][t]]
 if t=="PARK":pts=pts[4:]
 for x,z in pts:cyl(x,z,.08,2.35,.14,'293946','Junction')
 for (x,z),(u,v) in zip(pts,pts[1:]):
  l=hypot(u-x,v-z);ang=atan2(v-z,u-x)
  box((x+u)/2,(z+v)/2,.08,l,4.7,.14,'293946','Road',ang)
  for j in range(int(l/3)):
   r=(j+.5)/int(l/3)
   box(x+r*(u-x),z+r*(v-z),.17,1.35,.12,.04,'c4cbd0','Stripe',ang)
for x,z in data['nodes'].values():
 if (x,z) in [(-26,-11),(32,2),(-36,4),(-16,21)]:
  box(x,z,.15,8,6,.06,'394958')
  for s in [-1,1]:box(x,z+s*2.8,.2,8,.15,.06,gold)
# Loading excavator
box(-22,-17,1,6,3,1.6,ink);box(-22,-17,2.25,5,3.4,1.5,gold)
box(-23,-16.5,3.8,2.3,2,2,glass);box(-23,-16.5,4.86,2.6,2.3,.22,gold)
beam((-22,-16,3),(-25,-14,8),1,1,gold);beam((-25,-14,8),(-27,-11,5),.72,.8,gold)
box(-27,-11,4.9,1.65,2,1,ink)
for x in [30,35,40]:
 cyl(x,-6,3.35,2.12,6.6,white);cyl(x,-6,5.1,2.16,1.05,teal);cyl(x,-6,6.8,2.23,.38,ink)
beam((34,-6,7),(41,4,3),1.3,1.6,ink)
for x,z in [(-23,9),(-14,12),(-40,-8)]:
 box(x,z,1.6,6,4,3.2,white);box(x,z,3.35,6.4,4.4,.3,teal)
 box(x,z+2.03,1.8,5,.1,1,glass)
for x,z in [(-32,-13),(25,1),(-9,18),(-40,3),(20,-16)]:
 cyl(x,z,3,.15,6,ink);box(x,z,6,2,.6,.7,white)
for i in range(65):
 x,z=random.choice([(-14,-16),(15,0),(-20,1),(39,10)])
 r=random.uniform(.4,1.75)
 b.ops.mesh.primitive_ico_sphere_add(subdivisions=1,radius=r,location=(x+random.uniform(-4,4),-z+random.uniform(-2,2),r*.48))
 paint(b.context.object,random.choice(['8696a1','40515c','53606c']),'Ore')
for i in range(38):
 x=random.uniform(-32,33);z=random.choice([random.uniform(25,28),random.uniform(-29,-26)])
 h=random.uniform(2,4)
 b.ops.mesh.primitive_cone_add(vertices=7,radius1=1,depth=h,location=(x,-z,h/2))
 paint(b.context.object,'236264','Pine')
b.ops.object.select_all(action='SELECT');b.context.view_layer.objects.active=b.context.selected_objects[0];b.ops.object.join();b.context.object.name='NorthPit'
export('mine')
