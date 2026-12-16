export const meta = {
  name: 'slicy-step',
  description: 'One step of the Slicy 2 change: implement, review from two angles, fix, verify',
  phases: [
    { title: 'Implement', detail: 'one agent builds the step from its spec' },
    { title: 'Review', detail: 'two independent reviewers: one reads, one runs' },
    { title: 'Fix', detail: 'findings are fixed or rejected with reasons' },
    { title: 'Verify', detail: 'each finding is checked again, suites re-run' },
  ],
}

const BRIEF = '/tmp/claude-0/s/909065034985/scratchpad/brief/BRIEF.md'
const a = args

const CMD = { type: 'array', items: { type: 'object', properties: { command: { type: 'string' }, result: { type: 'string' } }, required: ['command', 'result'] } }
const STRINGS = { type: 'array', items: { type: 'string' } }
const IMPL_SCHEMA = {
  type: 'object',
  properties: { summary: { type: 'string' }, files_changed: STRINGS, commands_run: CMD, unverified: STRINGS, open_issues: STRINGS, notes_for_next: STRINGS },
  required: ['summary', 'files_changed', 'commands_run', 'unverified', 'open_issues', 'notes_for_next'],
}
const REVIEW_SCHEMA = {
  type: 'object',
  properties: {
    findings: { type: 'array', items: { type: 'object', properties: {
      id: { type: 'string' }, severity: { type: 'string', enum: ['critical', 'major', 'minor'] },
      title: { type: 'string' }, evidence: { type: 'string' }, suggestion: { type: 'string' } },
      required: ['id', 'severity', 'title', 'evidence', 'suggestion'] } },
    checks_done: STRINGS,
    verdict: { type: 'string' },
  },
  required: ['findings', 'checks_done', 'verdict'],
}
const FIX_SCHEMA = {
  type: 'object',
  properties: {
    resolutions: { type: 'array', items: { type: 'object', properties: {
      id: { type: 'string' }, status: { type: 'string', enum: ['fixed', 'rejected', 'deferred'] }, note: { type: 'string' } },
      required: ['id', 'status', 'note'] } },
    files_changed: STRINGS, commands_run: CMD, open_issues: STRINGS,
  },
  required: ['resolutions', 'files_changed', 'commands_run', 'open_issues'],
}
const VERIFY_SCHEMA = {
  type: 'object',
  properties: {
    checked: { type: 'array', items: { type: 'object', properties: {
      id: { type: 'string' }, resolved: { type: 'boolean' }, evidence: { type: 'string' } }, required: ['id', 'resolved', 'evidence'] } },
    new_findings: { type: 'array', items: { type: 'object', properties: {
      id: { type: 'string' }, severity: { type: 'string', enum: ['critical', 'major', 'minor'] }, title: { type: 'string' }, evidence: { type: 'string' }, suggestion: { type: 'string' } },
      required: ['id', 'severity', 'title', 'evidence', 'suggestion'] } },
    commands_run: CMD,
    verdict: { type: 'string' },
  },
  required: ['checked', 'new_findings', 'commands_run', 'verdict'],
}

const common = `Shared brief (read it completely first): ${BRIEF}
The task of this step: ${a.spec}
Step: ${a.step}. Tree: ${a.tree}. The step starts from commit ${a.base}.
Files that belong to this step: ${a.scope}. Other agents work in parallel on other files (possibly in the same tree) - leave their files alone and ignore their changes.
${a.extra || ''}`

const commonImpl = `Shared brief (read it completely first): ${BRIEF}
The task of this step: ${a.spec}
Step: ${a.step}. Tree: ${a.tree}.
Files that belong to this step: ${a.scope}. Other agents work in parallel on other files (possibly in the same tree) - leave their files alone and ignore their changes.
${a.extra || ''}`

const implPrompt = `You are one of several engineers working in parallel on version 2 of the Android app "Slicy".

${commonImpl}

Work until the step's "Done means" holds, or until you can show precisely why a part cannot be done here. Verify as you go: build, run the tests, look at the results, fix what fails. Do not commit anything.

Your final answer is the structured report (BRIEF section 7). Be exact and honest: two independent reviewers and then the orchestrator will check every claim against the tree.`

const reviewIntro = (impl) => `You are an independent reviewer. Another engineer has just finished one step of version 2 of the Android app "Slicy". Your job is to find what is wrong or missing before others build on it. Assume the work has defects and the report is too optimistic until you have checked it yourself.

${common}

The implementer's report - claims, not facts:
${JSON.stringify(impl, null, 1)}

The step started from commit ${a.base} (work in progress may have been committed since as "WIP" snapshots, so HEAD is not the start). What the step changed: \`git -C ${a.tree} diff --stat ${a.base}\`, \`git -C ${a.tree} diff ${a.base}\` (committed and uncommitted together), plus untracked files (\`git -C ${a.tree} status --short\`). The state before the step: \`git -C ${a.tree} show ${a.base}:<path>\`.

Look for, with evidence (file:line, quoted code, command output):
- parts of the task that are not done, only partly done, or only claimed;
- bugs: wrong logic, unhandled cases, crashes, races, leaks, lifecycle errors, lost updates;
- regressions: anything version 1.0.0 could do that got lost or broken;
- violations of the rules in BRIEF section 2 (privacy and network, scope, dependencies, Android API level, both languages complete);
- breaks of the additive API rule (BRIEF section 6.4): an existing JNI function, Kotlin engine API or data class that changed its name, signature or meaning, or a JSON document that lost or renamed a field; in the app trees, edits to files that another tree owns (the ownership block of the step spec) beyond the small hooks the spec allows;
- tests that cannot fail, that only test a mock, or that were weakened; missing tests for risky logic;
- claims in the report that the tree does not support.

Report findings by severity: critical (wrong results, crash, data or privacy problem, a required function missing), major (clearly wrong or missing, but limited), minor (small but worth fixing). Each finding needs concrete evidence and a concrete suggestion. No style nitpicks, no praise. If you cannot tell whether something is a defect, say what would have to be checked. List what you checked.`

const readerPrompt = (impl) => `${reviewIntro(impl)}

You are the READING reviewer: review by reading the code and reasoning about it. Do not run builds or test suites - a second reviewer is doing that right now and you would collide. Quick read-only commands are fine. Do not modify anything in the tree.
${a.readFocus || ''}`

const runnerPrompt = (impl) => `${reviewIntro(impl)}

You are the RUNNING reviewer: verify by executing. Run the builds and test suites the task names yourself and compare the results with the report. Then try to break the work with probes of your own (extra test cases, scripts, unusual inputs). Keep probes in /tmp/claude-0/s/909065034985/scratchpad/agents/${a.step}-review/. If a probe has to live in the tree to run, remove it again before you finish: the tree must end exactly as you found it. Describe every failing probe precisely enough that someone else can turn it into a permanent test.
${a.runFocus || ''}`

const fixPrompt = (impl, findings, round) => `You are an engineer on version 2 of the Android app "Slicy". One step was implemented and then checked by independent reviewers. Fix what they found${round > 1 ? ' (second round: these points were still open after the first fixes)' : ''}.

${common}

The implementer's report:
${JSON.stringify(impl, null, 1)}

The findings:
${JSON.stringify(findings, null, 1)}

For every finding: check it yourself first - reviewers can be wrong. If it is real, fix the cause properly and add a regression test where that makes sense. If it is not real or outside the scope of the request, reject it with the evidence. Defer only what truly cannot be done within this step, and say why. Critical and major findings must not stay open without a hard reason. Never weaken or delete a test to get it to pass.

Then run the complete builds and test suites of the step again. Do not commit anything. Report per finding id: fixed, rejected or deferred, with a short note.`

const verifyPrompt = (findings, fix) => `You are an independent verifier for one step of version 2 of the Android app "Slicy". Reviewers found defects; an engineer says what was fixed. Check that.

${common}

The findings:
${JSON.stringify(findings, null, 1)}

The engineer's resolutions - claims, not facts:
${JSON.stringify(fix, null, 1)}

For every finding: check in the tree whether it is really resolved (read the code, run the specific test or probe). For rejected or deferred findings judge whether the reason holds; if it does not, the finding is unresolved. Then run the complete builds and test suites of the step again and look for defects that the fixes introduced. Do not modify the tree (temporary probes must be removed again). Report per finding id whether it is resolved, with evidence, and any new findings with id, severity, evidence and suggestion.`

phase('Implement')
const impl = await agent(implPrompt, { label: `${a.step}: implement`, phase: 'Implement', schema: IMPL_SCHEMA })
if (!impl) return { step: a.step, error: 'the implementing agent returned nothing' }

phase('Review')
const reviews = await parallel([
  () => agent(readerPrompt(impl), { label: `${a.step}: review by reading`, phase: 'Review', schema: REVIEW_SCHEMA }),
  () => agent(runnerPrompt(impl), { label: `${a.step}: review by running`, phase: 'Review', schema: REVIEW_SCHEMA }),
])
const reviewsMissing = ['reading', 'running'].filter((_, i) => !reviews[i])
if (reviewsMissing.length === 2) return { step: a.step, impl, error: 'both reviewers returned nothing - the step is NOT reviewed' }
if (reviewsMissing.length) log(`${a.step}: the review by ${reviewsMissing[0]} returned nothing - only one review`)
const findings = []
reviews.forEach((r, i) => {
  if (!r) return
  r.findings.forEach((f, n) => findings.push({ ...f, id: (i === 0 ? 'R' : 'T') + (n + 1) }))
})
log(`${a.step}: ${findings.length} findings (${findings.filter(f => f.severity === 'critical').length} critical, ${findings.filter(f => f.severity === 'major').length} major)`)
if (!findings.length) return { step: a.step, impl, reviews, reviewsMissing, findings, rounds: [] }

const rounds = []
let open = findings
for (let round = 1; round <= 2 && open.length; round++) {
  phase('Fix')
  const fix = await agent(fixPrompt(impl, open, round), { label: `${a.step}: fix (round ${round})`, phase: 'Fix', schema: FIX_SCHEMA })
  if (!fix) { rounds.push({ round, error: 'the fixing agent returned nothing', open }); break }
  phase('Verify')
  const verify = await agent(verifyPrompt(open, fix), { label: `${a.step}: verify (round ${round})`, phase: 'Verify', schema: VERIFY_SCHEMA })
  rounds.push({ round, fix, verify })
  if (!verify) break
  const byId = {}
  open.forEach(f => { byId[f.id] = f })
  const still = verify.checked.filter(c => !c.resolved && byId[c.id]).map(c => ({ ...byId[c.id], evidence: byId[c.id].evidence + '\nVerifier: ' + c.evidence }))
  const fresh = verify.new_findings.map((f, n) => ({ ...f, id: 'V' + round + '-' + (n + 1) }))
  // a second round only for what matters; minor leftovers go to the orchestrator
  open = still.concat(fresh).filter(f => f.severity !== 'minor' || round === 1 && still.concat(fresh).some(g => g.severity !== 'minor'))
  if (!open.some(f => f.severity !== 'minor')) { rounds[rounds.length - 1].leftover = still.concat(fresh); break }
}
return { step: a.step, impl, reviewsMissing, findings, rounds }
