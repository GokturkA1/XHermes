import fs from 'node:fs';
import path from 'node:path';

const LOCALES_DIR = path.resolve('src/i18n/locales');
const BASE_FILE = path.join(LOCALES_DIR, 'en.json');
const RES_DIR = path.resolve('android/app/src/main/res');

let hasError = false;

function fail(msg) {
  console.error(`ERROR: ${msg}`);
  hasError = true;
}

function extractPlaceholders(str) {
  const matches = str.match(/\{[a-zA-Z0-9_]+\}/g) || [];
  return [...new Set(matches)].sort();
}

// 1. Validate JSON locale files
if (!fs.existsSync(BASE_FILE)) {
  fail(`Missing base locale file: ${BASE_FILE}`);
  process.exit(1);
}

const baseRaw = fs.readFileSync(BASE_FILE, 'utf8');
let baseDict;
try {
  baseDict = JSON.parse(baseRaw);
} catch (e) {
  fail(`Invalid JSON in en.json: ${e.message}`);
  process.exit(1);
}

if (!baseDict || typeof baseDict !== 'object' || Array.isArray(baseDict)) {
  fail('en.json must be a flat JSON object');
  process.exit(1);
}

const baseKeys = Object.keys(baseDict);
for (const k of baseKeys) {
  if (typeof baseDict[k] !== 'string') {
    fail(`en.json key "${k}" must have a string value`);
  }
}

const localeFiles = fs
  .readdirSync(LOCALES_DIR)
  .filter(f => f.endsWith('.json'))
  .sort();

console.log(`Checking ${localeFiles.length} JSON locale file(s) against en.json (${baseKeys.length} keys)...`);

for (const file of localeFiles) {
  const fullPath = path.join(LOCALES_DIR, file);
  let dict;
  try {
    dict = JSON.parse(fs.readFileSync(fullPath, 'utf8'));
  } catch (e) {
    fail(`${file}: invalid JSON (${e.message})`);
    continue;
  }
  if (!dict || typeof dict !== 'object' || Array.isArray(dict)) {
    fail(`${file}: root must be a flat JSON object`);
    continue;
  }

  let translated = 0;
  for (const [key, val] of Object.entries(dict)) {
    if (typeof val !== 'string') {
      fail(`${file}: key "${key}" must be a string`);
      continue;
    }
    if (!(key in baseDict)) {
      console.warn(`WARN: ${file}: extra key not in en.json -> "${key}"`);
      continue;
    }
    if (val.trim().length > 0) translated += 1;

    const expectedPh = extractPlaceholders(baseDict[key]);
    const actualPh = extractPlaceholders(val);
    if (expectedPh.join(',') !== actualPh.join(',')) {
      fail(
        `${file}: placeholder mismatch for "${key}" — expected [${expectedPh.join(', ')}], got [${actualPh.join(', ')}]`,
      );
    }
  }

  const pct = baseKeys.length ? Math.round((translated / baseKeys.length) * 100) : 100;
  console.log(`  ✓ ${file}: ${translated}/${baseKeys.length} keys (${pct}%)`);
}

// 2. Validate Android strings.xml files
if (fs.existsSync(RES_DIR)) {
  const valueDirs = fs
    .readdirSync(RES_DIR, { withFileTypes: true })
    .filter(d => d.isDirectory() && (d.name === 'values' || d.name.startsWith('values-')))
    .map(d => d.name)
    .sort();

  for (const dir of valueDirs) {
    const xmlPath = path.join(RES_DIR, dir, 'strings.xml');
    if (!fs.existsSync(xmlPath)) continue;
    const xml = fs.readFileSync(xmlPath, 'utf8');
    if (!xml.includes('<resources>') || !xml.includes('</resources>')) {
      fail(`${dir}/strings.xml: missing <resources> wrapper`);
      continue;
    }
    // Detect unescaped ampersands (not followed by amp;|lt;|gt;|quot;|apos;|#...)
    const badAmp = xml.match(/&(?!amp;|lt;|gt;|quot;|apos;|#[0-9]+;|#x[0-9a-fA-F]+;)/g);
    if (badAmp) {
      fail(`${dir}/strings.xml: contains unescaped '&' character(s) — use '&amp;'`);
    }
    const openCount = (xml.match(/<string\s+name="[^"]+">/g) || []).length;
    const closeCount = (xml.match(/<\/string>/g) || []).length;
    if (openCount !== closeCount || openCount === 0) {
      fail(`${dir}/strings.xml: mismatched <string> tags (open=${openCount}, close=${closeCount})`);
    } else {
      console.log(`  ✓ ${dir}/strings.xml: ${openCount} string resource(s) valid`);
    }
  }
}

if (hasError) {
  console.error('\ni18n validation failed.');
  process.exit(1);
}
console.log('\nAll i18n & Weblate checks passed!');
