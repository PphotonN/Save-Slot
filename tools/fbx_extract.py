from __future__ import annotations
import json, math, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from parse_fbx import parse, Node

ROOT=Path(__file__).resolve().parents[1]
SRC=Path(sys.argv[1]).resolve() if len(sys.argv)>1 else ROOT/'source-assets'/'cartridge 2.fbx'
OUT=Path(sys.argv[2]).resolve() if len(sys.argv)>2 else ROOT/'android'/'app'/'src'/'main'/'assets'/'cartridge-slot-model.json'
# Normals are rebuilt rather than taken from the export: faces closer than this angle shade as
# one smooth surface (bevels, chamfers), sharper creases stay hard. See smooth_normals().
SMOOTH_ANGLE=float(sys.argv[3]) if len(sys.argv)>3 else 50.0

def child(node,name):
    return next(c for c in node.children if c.name==name)

def prop_map(node):
    p70=next((c for c in node.children if c.name=='Properties70'),None)
    out={}
    if p70:
        for p in p70.children:
            if p.name=='P' and p.props:
                out[p.props[0]]=p.props[4:]
    return out

version,roots=parse(SRC)
objects=next(n for n in roots if n.name=='Objects')
connections=next(n for n in roots if n.name=='Connections')
# IDs and names
by_id={n.props[0]:n for n in objects.children if n.props and isinstance(n.props[0],int)}
# Map model -> geometry/materials in connection order
model_geometries={}
model_materials={}
model_parent={}
for c in connections.children:
    if c.name!='C' or len(c.props)<3: continue
    rel,src,dst=c.props[:3]
    if rel!='OO': continue
    sn=by_id.get(src); dn=by_id.get(dst)
    if not sn or not dn: continue
    if sn.name=='Geometry' and dn.name=='Model': model_geometries[dst]=src
    if sn.name=='Material' and dn.name=='Model': model_materials.setdefault(dst,[]).append(src)
    if sn.name=='Model' and dn.name=='Model': model_parent[src]=dst

materials={}
for n in objects.children:
    if n.name!='Material': continue
    mid=n.props[0]
    name=n.props[1].split('\x00')[0]
    pm=prop_map(n)
    diffuse=pm.get('DiffuseColor',[0.3,0.3,0.3])[:3]
    rough=(pm.get('3dsMax|Parameters|roughness') or pm.get('Shininess') or [0.55])[0]
    metal=(pm.get('3dsMax|Parameters|metalness') or [0.0])[0]
    materials[mid]={'name':name,'color':[round(float(x),6) for x in diffuse], 'roughness':float(rough), 'metalness':float(metal)}

meshes=[]
for model in [n for n in objects.children if n.name=='Model' and n.props[2]=='Mesh']:
    model_id=model.props[0]
    model_name=model.props[1].split('\x00')[0]
    gid=model_geometries.get(model_id)
    g=by_id[gid]
    geo_name=g.props[1].split('\x00')[0]
    d={c.name:c for c in g.children}
    pos=d['Vertices'].props[0]
    pvi=d['PolygonVertexIndex'].props[0]
    # polygon vertex occurrence indices
    polys=[]; poly_occ=[]; cur=[]; occ=[]
    pv_counter=0
    for idx in pvi:
        if idx<0:
            cur.append(-idx-1); occ.append(pv_counter); pv_counter+=1
            polys.append(cur); poly_occ.append(occ); cur=[]; occ=[]
        else:
            cur.append(idx); occ.append(pv_counter); pv_counter+=1
    normal_el=d['LayerElementNormal']
    nd={c.name:c for c in normal_el.children}
    normals=nd['Normals'].props[0]
    nidx=nd.get('NormalsIndex')
    nidx=nidx.props[0] if nidx else list(range(len(pvi)))
    uv_el=d['LayerElementUV']
    ud={c.name:c for c in uv_el.children}
    uvs=ud['UV'].props[0]
    uidx=ud.get('UVIndex')
    uidx=uidx.props[0] if uidx else list(range(len(pvi)))
    mat_el=d['LayerElementMaterial']
    md={c.name:c for c in mat_el.children}
    mat_indices=md['Materials'].props[0]
    mat_ids=model_materials.get(model_id,[])
    groups=[]
    for mi,mat_id in enumerate(mat_ids):
        verts=[]
        for pi,(poly,occs) in enumerate(zip(polys,poly_occ)):
            if mat_indices[pi] != mi: continue
            # already triangles, fan fallback
            for k in range(1,len(poly)-1):
                for j in (0,k,k+1):
                    vi=poly[j]; oi=occs[j]
                    ni=nidx[oi]; ui=uidx[oi]
                    x,y,z=pos[vi*3:vi*3+3]
                    nx,ny,nz=normals[ni*3:ni*3+3]
                    u,v=uvs[ui*2:ui*2+2]
                    # UVs in FBX are bottom-left; canvas images are top-left.
                    verts.extend([x,y,z,nx,ny,nz,u,1-v])
        if verts:
            mat=materials[mat_id]
            groups.append({'material':mat['name'],'color':mat['color'],'roughness':mat['roughness'],'metalness':mat['metalness'],'vertices':verts})
    for name,vals in prop_map(model).items():
        if name.startswith(('Lcl','Geometric')) and name!='Lcl Scaling' and any(abs(float(x))>1e-6 for x in vals[:3]):
            print('WARNING: transform ignored on',model_name,name,vals)
    meshes.append({'id':model_id,'sourceModel':model_name,'sourceGeometry':geo_name,'groups':groups})

def smooth_normals(verts, max_angle):
    """Area- and angle-weighted vertex normals with a crease angle.

    Every corner averages the faces that share its position and lie within max_angle of its own
    face, each weighted by face area times the corner angle. Big flat faces therefore stay flat
    right up to their edges, while a bevel or chamfer between them shades as one continuous curve
    from one face's normal to the other's. That is what removes the faceting: the export either
    split every edge (flat-shaded bevels read as stripes) or averaged everything (flat faces picked
    up gradients from their rounded corners)."""
    cos_max=math.cos(math.radians(max_angle))
    n=len(verts)//8
    faces=[]
    by_pos={}
    key=lambda i:(round(verts[i*8],3),round(verts[i*8+1],3),round(verts[i*8+2],3))
    for t in range(0,n,3):
        P=[verts[(t+i)*8:(t+i)*8+3] for i in range(3)]
        a=[P[1][k]-P[0][k] for k in range(3)]; b=[P[2][k]-P[0][k] for k in range(3)]
        fn=[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]
        l=math.sqrt(sum(x*x for x in fn))
        if l<1e-12: faces.append(None); continue
        fn=[x/l for x in fn]
        # Keep the exported facing: if the winding disagrees with the exported normals, flip.
        src=[sum(verts[(t+i)*8+3+k] for i in range(3)) for k in range(3)]
        if sum(fn[k]*src[k] for k in range(3))<0: fn=[-x for x in fn]
        corners=[]
        for i in range(3):
            e1=[P[(i+1)%3][k]-P[i][k] for k in range(3)]; e2=[P[(i+2)%3][k]-P[i][k] for k in range(3)]
            l1=math.sqrt(sum(x*x for x in e1)); l2=math.sqrt(sum(x*x for x in e2))
            ang=math.acos(max(-1,min(1,sum(e1[k]*e2[k] for k in range(3))/(l1*l2)))) if l1>0 and l2>0 else 0
            corners.append(ang)
        faces.append((fn,l/2,corners))
        for i in range(3): by_pos.setdefault(key(t+i),[]).append((t//3,i))
    out=list(verts)
    for t in range(0,n,3):
        f=faces[t//3]
        if f is None: continue
        fn=f[0]
        for i in range(3):
            acc=[0.0,0.0,0.0]
            for fi,ci in by_pos[key(t+i)]:
                g=faces[fi]
                if sum(fn[k]*g[0][k] for k in range(3))<cos_max: continue
                w=g[1]*g[2][ci]
                for k in range(3): acc[k]+=g[0][k]*w
            l=math.sqrt(sum(x*x for x in acc)) or 1
            for k in range(3): out[(t+i)*8+3+k]=acc[k]/l
    return out

def root_of(mid):
    while mid in model_parent: mid=model_parent[mid]
    return mid

# A child object moves with its parent (the contacts are parented to the cartridge), so the role
# comes from the top-level ancestor: the hierarchy that carries the box-art label is the cartridge.
cartridge_roots={root_of(m['id']) for m in meshes if any(g['material']=='boxart' for g in m['groups'])}
for m in meshes:
    m['role']='cartridge' if root_of(m.pop('id')) in cartridge_roots else 'slot'
    for g in m['groups']:
        if g['material']!='boxart':
            g['vertices']=smooth_normals(g['vertices'],SMOOTH_ANGLE)
        g['vertices']=[round(float(x),5) for x in g['vertices']]

payload={'version':2,'source':SRC.name,'coordinateSystem':'X right, Y up, Z depth; inserted pose at origin','meshes':meshes}
OUT.write_text(json.dumps(payload,separators=(',',':')),encoding='utf-8')
print('wrote',OUT,OUT.stat().st_size)
for m in meshes:
    print(m['role'],m['sourceModel'],[(g['material'],len(g['vertices'])//8) for g in m['groups']])
