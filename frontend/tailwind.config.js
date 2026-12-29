/** @type {import('tailwindcss').Config} */
export default {
  darkMode: 'class',
  content: ['./index.html', './src/**/*.{ts,tsx,js,jsx}'],
  theme: {
    extend: {
      colors: {
        obsidian: {
          950: '#111110',
          900: '#161614',
          850: '#191816',
          800: '#21201D',
          700: '#2B2925',
          600: '#3B3832',
        },
        linen: {
          50: '#FDFCF9',
          100: '#F6F4EF',
          200: '#EFECE5',
          300: '#E2DDD3',
          400: '#CFC8BA',
        },
        sage: {
          50: '#EDF5F0',
          100: '#D4E7DC',
          400: '#64A383',
          500: '#4E8C6E',
          600: '#3D7559',
          700: '#2C624A',
          800: '#224E3B',
        },
        bullion: {
          50: '#FAF5E8',
          100: '#F1E4C3',
          400: '#D3AE62',
          500: '#C69C4E',
          600: '#B58A3C',
          700: '#9A7228',
        },
        terra: {
          400: '#D27970',
          500: '#C9645B',
          600: '#B2443B',
        },
      },
      fontFamily: {
        sans: ['-apple-system', 'BlinkMacSystemFont', '"Segoe UI Variable"', '"Segoe UI"', 'system-ui', 'sans-serif'],
        mono: ['"SF Mono"', '"Cascadia Mono"', 'Consolas', 'monospace'],
      },
    },
  },
  plugins: [],
};
