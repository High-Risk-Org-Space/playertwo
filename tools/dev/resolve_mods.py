# Dev helper: resolve Modrinth slugs (+required deps) to Fabric version ids for -PtestMods-<mc>=... (see gradle/fabric-module.gradle).
# usage: resolve_mods.py <mc-version> <slug>...   Libraries a mod nests (JiJ) may need -PtestModJars-<mc>=<dir> or raw/<maven coords>.
import sys,json,urllib.request
mc=sys.argv[1]; roots=sys.argv[2:]; loader='fabric'
if roots[:1]==['--loader']: loader,roots=roots[1],roots[2:]
seen={}
def get(u):
    return json.load(urllib.request.urlopen(urllib.request.Request(u,headers={'User-Agent':'dev-test-resolver'})))
def res(p):
    if p in seen: return
    d=get(f'https://api.modrinth.com/v2/project/{p}/version?loaders=%5B%22{loader}%22%5D&game_versions=%5B%22{mc}%22%5D')
    pj=get(f'https://api.modrinth.com/v2/project/{p}')
    seen[p]=None
    if not d: print('NONE',p,file=sys.stderr); return
    x=d[0]; seen[p]=f"{pj['slug']}:{x['id']}"
    for y in x['dependencies']:
        if y['dependency_type']=='required' and y.get('project_id') and y['project_id']!='P7dR8mSH': res(y['project_id'])
for r in roots: res(r)
print(','.join(v for v in seen.values() if v))
