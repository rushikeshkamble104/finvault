const CATEGORY_ORDER = {
  bank: 1,
  fd: 2,
  rd: 3,
  stocks: 4,
  mutual: 5,
  other: 6,
};

export function normalizeAssetCategory(category = '') {
  const c = String(category).trim().toLowerCase();
  if (c === 'bank' || c.includes('savings') || c.includes('current')) return 'bank';
  if (c === 'fd' || c.includes('fixed deposit') || c === 'fixed deposit') return 'fd';
  if (c === 'rd' || c.includes('recurring deposit') || c === 'recurring deposit') return 'rd';
  if (c.includes('stock')) return 'stocks';
  if (c.includes('mutual')) return 'mutual';
  return 'other';
}

export function getCategorySortRank(category) {
  return CATEGORY_ORDER[normalizeAssetCategory(category)] ?? CATEGORY_ORDER.other;
}

export function sortAssetsForOverview(assets = []) {
  return [...assets].sort((a, b) => {
    const rankDiff = getCategorySortRank(a?.category) - getCategorySortRank(b?.category);
    if (rankDiff !== 0) return rankDiff;
    const nameA = (a?.name || a?.bankName || '').toString().trim().toLowerCase();
    const nameB = (b?.name || b?.bankName || '').toString().trim().toLowerCase();
    return nameA.localeCompare(nameB, undefined, { sensitivity: 'base' });
  });
}

export function filterAssetsForOverview(assets = [], { search = '', category = 'all' } = {}) {
  const q = search.trim().toLowerCase();
  return assets.filter((asset) => {
    const cat = normalizeAssetCategory(asset?.category);
    if (category !== 'all' && cat !== category) return false;
    if (!q) return true;
    const haystack = [
      asset?.name,
      asset?.bankName,
      asset?.category,
    ]
      .filter(Boolean)
      .join(' ')
      .toLowerCase();
    return haystack.includes(q);
  });
}

export const ASSET_FILTER_OPTIONS = [
  { value: 'all', label: 'All categories' },
  { value: 'bank', label: 'Bank accounts' },
  { value: 'fd', label: 'Fixed deposits (FD)' },
  { value: 'rd', label: 'Recurring deposits (RD)' },
  { value: 'stocks', label: 'Stocks' },
  { value: 'mutual', label: 'Mutual funds' },
];
