# Project skills (omp / agents convention)

Vendored [ponytail](https://github.com/DietrichGebert/ponytail) skills, discovered by omp's
`agents` provider at project scope (`agents:project`), so every session in this repo gets them
without touching user-level config.

| Skill | Invoke | What it does |
|---|---|---|
| `ponytail` | `/skill:ponytail [lite\|full\|ultra\|off]` | Laziest-complete-change mode: smallest diff that fully solves the task, reply names what was skipped and the risk |
| `ponytail-review` | `/skill:ponytail-review` | Review of a change: bugs, security, load, missing tests, speed, what to cut |
| `ponytail-audit` | `/skill:ponytail-audit` | Same review for the whole repo, ranked; one-shot report |
| `ponytail-debt` | `/skill:ponytail-debt` | Ledger of `shortcut:` comments and their upgrade triggers |
| `ponytail-gain` | `/skill:ponytail-gain` | Published benchmark scoreboard (not this repo's numbers) |
| `ponytail-help` | `/skill:ponytail-help` | Reference card: levels, skills, config |

Upstream files are copied verbatim from `skills/<name>/SKILL.md` at commit
`ebd8654c2c627f721eb8f9c0d1bd4090a29f9e10` (2026-11-22), MIT, see `LICENSE`.
Only the skills are vendored; ponytail's always-on rules file and its Node lifecycle hooks
(levels, band, mode flag) are not installed. Level switching therefore lives in the prompt
(`/skill:ponytail lite`), not in a persisted flag.

Refresh:

```bash
SHA=<upstream-commit>
for s in ponytail ponytail-audit ponytail-debt ponytail-gain ponytail-help ponytail-review; do
  curl -fsS -o ".agents/skills/$s/SKILL.md" \
    "https://raw.githubusercontent.com/DietrichGebert/ponytail/$SHA/skills/$s/SKILL.md"
done
```

Note: omp's native `.omp/skills` location is gated by `skills.enablePiProject`, which is `false`
in the user config; `.agents/skills` is read with `skills.enableAgentsProject` (default `true`),
so project discovery needs no config change. This repo's own rule that TDD is not used still
applies; ponytail's "leave one small test" advice yields to it.
