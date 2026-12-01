@echo off
setlocal
rem One-time setup for multi-agent collaboration. Safe to run again.
rem Run from anywhere: it switches to the repository root first.

cd /d "%~dp0.."
if not exist ".git" (
    echo [setup] Not a git repository root: %CD%
    exit /b 1
)

echo [setup] 1/5 Enable the pre-push hook
git config core.hooksPath scripts/git-hooks

echo [setup] 2/5 Create local folders
if not exist ".work" mkdir ".work"
if not exist ".claude" mkdir ".claude"

echo [setup] 3/5 Link .claude\skills to .agents\skills (directory junction, no admin needed)
if exist ".claude\skills" (
    echo [setup]     .claude\skills already exists, skipped
) else (
    mklink /J ".claude\skills" ".agents\skills"
)

echo [setup] 4/5 Create local HANDOFF.md / TASKS.md from templates
if not exist "HANDOFF.md" copy ".agents\templates\HANDOFF.md" "HANDOFF.md" >nul
if not exist "TASKS.md" copy ".agents\templates\TASKS.md" "TASKS.md" >nul
if not exist ".work\handoff-log.md" type nul > ".work\handoff-log.md"
if not exist ".work\test-account.properties" copy ".agents\templates\test-account.properties" ".work\test-account.properties" >nul

echo [setup] 5/5 Check that local files are ignored by git
git check-ignore -q HANDOFF.md || echo [setup] WARNING: HANDOFF.md is NOT ignored. Add gitignore-additions.txt to .gitignore first.
git check-ignore -q TASKS.md || echo [setup] WARNING: TASKS.md is NOT ignored.
git check-ignore -q .work || echo [setup] WARNING: .work is NOT ignored.
git check-ignore -q .claude || echo [setup] WARNING: .claude is NOT ignored.

echo [setup] Done.
endlocal
