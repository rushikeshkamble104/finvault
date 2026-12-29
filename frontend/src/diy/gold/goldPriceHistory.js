// Adapted from the chronological normalization and gap detection approach in
// GoldTracker/core/history_loader.py (MIT); see THIRD_PARTY_NOTICES.md.
// This app intentionally does not copy GoldTracker's fixed INR price bounds.

const readPositiveRate = (value) => {
  if (value === null || value === undefined || value === '') return null;
  const parsed = Number(value);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : null;
};

export function normalizeGoldPriceHistory(rows) {
  const byTimestamp = new Map();

  for (const row of Array.isArray(rows) ? rows : []) {
    const timestamp = Date.parse(row?.timestamp || '');
    if (!Number.isFinite(timestamp)) continue;

    const record = {
      timestamp: row.timestamp,
      time: timestamp,
      marketDate: row.marketDate,
      rate24K: readPositiveRate(row.rates?.['24K']),
      rate22K: readPositiveRate(row.rates?.['22K'])
    };
    if (record.rate24K === null && record.rate22K === null) continue;

    // If the provider repeats a quote timestamp, prefer its latest usable record.
    byTimestamp.set(timestamp, record);
  }

  const points = [...byTimestamp.values()].sort((a, b) => a.time - b.time);
  const gaps = [];
  for (let index = 1; index < points.length; index += 1) {
    const previous = points[index - 1];
    const current = points[index];
    const durationMs = current.time - previous.time;
    if (durationMs > 3 * 24 * 60 * 60 * 1000) {
      gaps.push({ from: previous.time, to: current.time, days: Math.floor(durationMs / 86400000) });
    }
  }

  const observedRates = points.flatMap(({ rate24K, rate22K }) =>
    [rate24K, rate22K].filter((rate) => rate !== null));
  const min = observedRates.length ? Math.min(...observedRates) : 0;
  const max = observedRates.length ? Math.max(...observedRates) : 1;
  const padding = max === min ? Math.max(Math.abs(max) * 0.02, 1) : (max - min) * 0.08;

  const chartPoints = [];
  points.forEach((point, index) => {
    if (index > 0 && gaps.some((gap) => gap.from === points[index - 1].time && gap.to === point.time)) {
      chartPoints.push({
        time: points[index - 1].time + (point.time - points[index - 1].time) / 2,
        rate24K: null,
        rate22K: null,
        gapSeparator: true
      });
    }
    chartPoints.push(point);
  });

  return {
    points,
    chartPoints,
    gaps,
    yDomain: [Math.max(0, min - padding), max + padding]
  };
}
