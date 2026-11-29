# Mobius

An Android browser that Claude can drive remotely through a custom MCP connector.

Claude -> relay MCP endpoint (Cloud Run) -> WebSocket -> Android app -> WebView

## Repo layout

- `/android`: Kotlin Android app (browser shell and WebView driver). TODO
- `/relay`: Node + TypeScript MCP relay server that Claude connects to and forwards commands over WebSocket. TODO
- `/protocol`: Protocol docs for messages between relay and app. TODO
- `/.claude/agents`: Claude Code subagent definitions for this repo. TODO

## Prerequisites

TODO

## Relay: run locally

TODO

## Android: build and install

TODO

## Pairing

TODO

## Deploy to Cloud Run

TODO

## Connect Claude

TODO

## Security

TODO

## License

MIT, see [LICENSE](LICENSE).
