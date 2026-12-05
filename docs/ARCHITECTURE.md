# Architecture

ValoriaLand is split into API, core, integrations, and test modules.

- `valorialand-api`: public immutable models and services
- `valorialand-core`: plugin bootstrap, database, business services, commands, scheduler
- `valorialand-integrations`: optional Vault, PlaceholderAPI, and adapter implementations
- `valorialand-test`: unit and integration tests
