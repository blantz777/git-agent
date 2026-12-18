#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Brian Lantz

# Usage: verify_run.sh <run number>  — copies new/* to runN-apps and rebuilds each app on its own.
# Works in $RUNS_DIR (default ~/ai-env/git-agent-runs).
set -u
cd "${RUNS_DIR:-$HOME/ai-env/git-agent-runs}" || exit 1
N=$1; D=run$N-apps
rm -rf "${D:?}"; mkdir "$D"
rsync -a --exclude node_modules --exclude .gradle --exclude build ~/ai-env/git-agent-workspace/new/ $D/
for app in $D/*; do
  name=$(basename $app)
  if [ -f $app/build.gradle.kts ]; then
    (cd $app && ./gradlew build --console=plain -q > ../$name.build.log 2>&1; echo "rc=$?" >> ../$name.build.log)
    cov=$(grep -o '<tfoot>.*</tfoot>' $app/build/reports/jacoco/test/html/index.html 2>/dev/null | sed 's/<[^>]*>/ /g' | tr -s ' ' | awk '{print "instr="$5" branch="$9" lines-missed="$12"/"$13}')
    echo "$name: $(tail -1 $D/$name.build.log) $cov"
  elif [ -f $app/package.json ]; then
    # A workspace app (apps/web, packages/*) installs at its root and builds in apps/web.
    web=$app; [ -f $app/apps/web/package.json ] && web=$app/apps/web
    log=$PWD/$D/$name.build.log; web=$PWD/$web
    (cd $app && npm install --silent --no-audit --no-fund > $log 2>&1 && cd $web \
      && npx --no-install tsc --noEmit -p . >> $log 2>&1 \
      && npx --no-install vite build --logLevel error >> $log 2>&1 \
      && NO_COLOR=1 npx --no-install vitest run >> $log 2>&1; echo "rc=$?" >> $log)
    echo "$name: $(tail -1 $D/$name.build.log) $(grep -E 'Tests +[0-9]|^All files|Coverage for' $D/$name.build.log | tr -s ' ' | tr '\n' ' ')"
  fi
done
