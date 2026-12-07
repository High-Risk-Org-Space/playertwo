# Telemetry receiver

A Cloudflare Worker with a D1 database. It only accepts `POST /v1/events` and `POST /v1/maps` (the blocks around a failure); there is no read or admin endpoint.

A push to `dev` that touches this directory, or a manual run of the `worker-deploy` workflow, applies `schema.sql` to the remote D1 database and deploys the worker. The workflow also creates the workers.dev subdomain and the `playertwo-telemetry` D1 database if the Cloudflare account has none, and prints the worker's address in the run summary. The receiver moved to the account the Actions token belongs to on 2026-12-07; data in the old account was not copied.

Manual commands, if you need them:

    wrangler d1 create playertwo-telemetry          # put the id in wrangler.toml
    wrangler d1 execute playertwo-telemetry --remote --file schema.sql   # run again when a table is added (IF NOT EXISTS)
    wrangler deploy                                 # the address is ENDPOINT in TelemetrySender, plus /events or /maps

An install is listed as waiting the first time it sends, and nothing it sends is kept until approved. Its ID is
shown by `/companion telemetry` and written into each `/companion report`.

    wrangler d1 execute playertwo-telemetry --remote --command "UPDATE installs SET state=1 WHERE substr(id,1,32)='<ID>'"

Use `state=2` to block one, and `DELETE FROM events WHERE substr(install,1,32)='<ID>'` (likewise `maps`, `unrecognised`) to remove what it sent.
Check the ID is 32 hex digits before putting it in a command. The same SQL works in the D1 console of the Cloudflare dashboard.
