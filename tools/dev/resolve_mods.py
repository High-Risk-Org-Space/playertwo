# Dev helper: resolve Modrinth slugs (+required deps) to Fabric version ids for -PtestMods-<mc>=... (see gradle/fabric-module.gradle).
# usage: resolve_mods.py <mc-version> <slug>...   Libraries a mod nests (JiJ) may need -PtestModJars-<mc>=<dir> or raw/<maven coords>.
# Metadata goes through the CI mod cache (tools/ci/mod_cache.py): a day-old
# resolution is reused, and a stale one beats a Modrinth HTTP 429.
import os,sys
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "ci"))
import mod_cache
mc=sys.argv[1]; roots=sys.argv[2:]; loader='fabric'
if roots[:1]==['--loader']: loader,roots=roots[1],roots[2:]
seen={}
def res(p):
    if p in seen: return
    d=mod_cache.get_json(f"versions-{p}-{loader}-{mc}",
        f'https://api.modrinth.com/v2/project/{p}/version?loaders=%5B%22{loader}%22%5D&game_versions=%5B%22{mc}%22%5D')
    pj=mod_cache.get_json(f"project-{p}", f'https://api.modrinth.com/v2/project/{p}')
    seen[p]=None
    if not d: print('NONE',p,file=sys.stderr); return
    x=d[0]; seen[p]=f"{pj['slug']}:{x['id']}"
    for y in x['dependencies']:
        if y['dependency_type']=='required' and y.get('project_id') and y['project_id']!='P7dR8mSH': res(y['project_id'])
for r in roots: res(r)
mod_cache.summary(f"resolve {loader}-{mc}")
print(','.join(v for v in seen.values() if v))
