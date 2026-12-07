# MieLib

[![powered by hexdoc](https://img.shields.io/endpoint?url=https://hexxy.media/api/v0/badge/hexdoc?label=1)](https://github.com/hexdoc-dev/hexdoc)

A lib for hex-addons

## GenHexBook

Dump a hexdoc project from a live server (resources + action registry) and build the real static site with hexdoc: see [`docs/genhexbook.md`](docs/genhexbook.md) (中英双语). Forks add Hex Casting addons in [`doc/genhexbook/mods.yml`](doc/genhexbook/mods.yml); GitHub Actions rebuilds the site and can deploy it to Cloudflare Pages and GitHub Pages.

## Pattern Studio

A zero-dependency local web tool (`tools/pattern-studio/`) for designing Hex Casting addon patterns on a hex grid, checking signature/shape conflicts across local addon repositories, browsing/editing existing patterns, and previewing diffs before writing code and lang files: see [`docs/pattern-studio.md`](docs/pattern-studio.md).
