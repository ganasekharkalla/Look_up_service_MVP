# Agent instructions

Before doing any work:

1. Read [docs/DESIGN.md](docs/DESIGN.md) for design background and build contracts (signatures, status mapping, config, provider beans, errors). The project overview is in the [root README](README.md).
2. Prefer small, focused changes that keep the project compiling. Do not change contracts in DESIGN.md (signatures, names, HTTP mapping) without explicit agreement.
3. Before saying you are done, run `./mvnw clean verify`. The Testcontainers tests need Docker running.
