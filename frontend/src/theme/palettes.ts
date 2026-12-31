export type ThemePalette = 'maroon' | 'emerald' | 'sapphire' | 'plum' | 'amber' | 'slate';

export interface ThemePaletteMeta {
  id: ThemePalette;
  label: string;
  swatch: string;
  accentDot: string;
}

export const THEME_PALETTES: ThemePaletteMeta[] = [
  { id: 'maroon', label: 'Royal Maroon', swatch: '#7B1E34', accentDot: '#D8B168' },
  { id: 'emerald', label: 'Emerald Jade', swatch: '#0F6B4E', accentDot: '#D8B168' },
  { id: 'sapphire', label: 'Midnight Sapphire', swatch: '#1D4E89', accentDot: '#D9B66C' },
  { id: 'plum', label: 'Imperial Plum', swatch: '#5B2A75', accentDot: '#DFB974' },
  { id: 'amber', label: 'Obsidian Amber', swatch: '#9A5B13', accentDot: '#E5C072' },
  { id: 'slate', label: 'Crimson Slate', swatch: '#394B59', accentDot: '#D6455D' },
];

const VALID_PALETTE_IDS = new Set<string>(THEME_PALETTES.map((p) => p.id));

export function normalizePalette(raw: unknown): ThemePalette {
  const val = typeof raw === 'string' ? raw.trim().toLowerCase() : '';
  return VALID_PALETTE_IDS.has(val) ? (val as ThemePalette) : 'maroon';
}
