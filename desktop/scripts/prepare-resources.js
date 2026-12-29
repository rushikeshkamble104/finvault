const fs = require('fs');
const path = require('path');

const repoRoot = path.resolve(__dirname, '..', '..');
const outRoot = path.resolve(__dirname, '..', 'resources', 'finvault-services');

fs.rmSync(outRoot, { recursive: true, force: true });
fs.mkdirSync(outRoot, { recursive: true });

// 1. Copy compiled Spring Boot backend JAR if present
const backendTarget = path.join(repoRoot, 'backend', 'target');
const outBackend = path.join(outRoot, 'backend');
fs.mkdirSync(outBackend, { recursive: true });
let jarCopied = false;
if (fs.existsSync(backendTarget)) {
  const jars = fs
    .readdirSync(backendTarget)
    .filter((f) => f.endsWith('.jar') && !f.endsWith('-plain.jar') && !f.includes('sources'));
  if (jars.length > 0) {
    fs.copyFileSync(path.join(backendTarget, jars[0]), path.join(outBackend, 'finvault-backend.jar'));
    jarCopied = true;
  }
}

// 2. Copy Python microservices without local venvs, caches, or tests
function copyPythonService(name) {
  const src = path.join(repoRoot, name);
  const dst = path.join(outRoot, name);
  if (!fs.existsSync(src)) return false;
  fs.cpSync(src, dst, {
    recursive: true,
    filter: (p) => {
      const base = path.basename(p);
      return base !== '.venv' && base !== '__pycache__' && base !== '.pytest_cache' && base !== 'tests' && !base.endsWith('.pyc');
    },
  });
  return true;
}

const workerCopied = copyPythonService('worker');
const vaultCopied = copyPythonService('vault-service');

// 3. Copy setup documentation so offline installs still have full docs
const setupDoc = path.join(repoRoot, 'docs', 'SETUP.md');
if (fs.existsSync(setupDoc)) {
  fs.mkdirSync(path.join(outRoot, 'docs'), { recursive: true });
  fs.copyFileSync(setupDoc, path.join(outRoot, 'docs', 'SETUP.md'));
}

console.log(
  `Prepared finvault-services (backendJar=${jarCopied}, worker=${workerCopied}, vaultService=${vaultCopied}) -> ${outRoot}`
);
