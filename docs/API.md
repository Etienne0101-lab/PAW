# PAW Local API

Start it in **Developer → Local API**. Binds `127.0.0.1` only. If a bearer
token is set, send `Authorization: Bearer <token>` on every route except
`/health`.

```bash
curl http://127.0.0.1:8080/health
curl http://127.0.0.1:8080/v1/models
curl http://127.0.0.1:8080/v1/system/status
curl -X POST http://127.0.0.1:8080/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{"messages":[{"role":"user","content":"Hello from localhost"}],"max_tokens":128}'
# streaming:
curl -N -X POST http://127.0.0.1:8080/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{"stream":true,"messages":[{"role":"user","content":"Count to five"}]}'
```

Responses follow the OpenAI shape, plus a `paw` object with measured
`tokens_per_sec` and `ttft_ms`. Requests share the single resident model and
queue behind chat/agent work — sequential scheduling is deliberate on 8 GB.
