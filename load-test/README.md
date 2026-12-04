# Load test (k6)

[`tickets.js`](tickets.js) drives `POST /tickets` on `printing-service` with
a random ticket type per request: ramp to 50 virtual users over 15s, hold for
60s, ramp down. Each VU fires requests back-to-back (closed model, no think
time), so the reported request rate is the throughput the service sustains at
that concurrency.

`200 OK` (ticket printed) and `409 Conflict` (out of toner/paper until
`resupply-service` refills it) are both expected; anything else counts as a
failure. Latency is reported overall and split by outcome
(`latency_printed_200`, `latency_rejected_409`).

## Run it

Needs only Docker — k6 runs in a container on the Compose network.

```bash
# from the repo root
docker compose up --build -d rabbitmq printing-service resupply-service
docker compose --profile loadtest run --rm k6
```

Tune with env vars: `VUS` (default 50), `DURATION` (steady-state, default
`60s`), e.g. `docker compose --profile loadtest run --rm -e VUS=100 k6`.

The full summary is written to `load-test/results/summary.json` (git-ignored).

The [Load test workflow](../.github/workflows/load-test.yml) runs the same
thing on a GitHub-hosted runner and publishes the summary to the run page.
