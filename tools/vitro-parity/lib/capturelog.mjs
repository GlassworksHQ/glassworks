// A probe can outlive /next and /begin. Keep its issuing batch until its answer, bounding lost
// requests like the runner's answer cache. Never guess the batch for an unknown or evicted id.
export class ProbeLog {
  #batches = new Map();

  request(id, current) {
    if (!current) return;
    this.#batches.set(id, current.id);
    if (this.#batches.size > 50) this.#batches.delete(this.#batches.keys().next().value);
  }

  answer({ id, result }) {
    const batch = this.#batches.get(id);
    this.#batches.delete(id);
    if (batch && result?.lockPulse) return `  ${batch} web: lock probe ${JSON.stringify(result.lockPulse)}`;
  }
}

// Sections are packed by width, so neither the chart index nor the case list identifies the fixture.
export function statisticsLogs(batch, sections, charts) {
  const lines = [];
  for (const chart of charts ?? []) {
    const section = sections?.[chart.section];
    if (!section || !chart.axis) continue;
    const sample = { widthPx: chart.w, ...chart.axis };
    lines.push(`  ${batch} vitro: w${section.width}/${section.case} statistics axis ${JSON.stringify(sample)}`);
  }
  return lines;
}
