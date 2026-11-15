# Agent Skills (git-agent)

One folder per skill, each with a `SKILL.md` (YAML front matter, then the instructions).
`SkillLibrary` adds a skill's instructions to a tool's coder prompt when
`git-agent.tool-skills[<tool>]` names it. This README is not a skill.

## Two copies — change both

**Skills live in two places — change both.** A skill git-agent uses is a copy:
`Ai-router/src/main/resources/skills/<name>/SKILL.md` (router chat) and
`git-agent/src/main/resources/skills/<name>/SKILL.md` (git-agent tool prompts). A change in one
location must be made in the other in the same change (`diff -r` the two `skills/<name>` folders to
check). Today: `increase-code-coverage`, copied from `~/.claude/skills/increase-code-coverage`.
