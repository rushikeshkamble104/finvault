const fs = require('fs');
const path = require('path');

const frontendDist = path.resolve(__dirname, '..', '..', 'frontend', 'dist');
const targetDir = path.resolve(__dirname, '..', 'renderer');

if (!fs.existsSync(frontendDist)) {
  console.error('frontend/dist does not exist. Run "npm --prefix frontend run build" first.');
  process.exit(1);
}

fs.rmSync(targetDir, { recursive: true, force: true });
fs.cpSync(frontendDist, targetDir, { recursive: true });
console.log(`Synced ${frontendDist} -> ${targetDir}`);
