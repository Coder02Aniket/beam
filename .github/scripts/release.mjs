#!/usr/bin/env node
import { appendFileSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..", "..");
const versionPath = join(root, "VERSION");
const readmePath = join(root, "README.md");
const VERSION_PATTERN = /^(\d+)\.(\d{2})$/;
const RELEASE_ROW_SUFFIX = "Current release tag; rebuilt on pushes to `main`, advanced by the release workflow";

function fail(message) {
  console.error(`::error::${message}`);
  process.exit(1);
}

function parseVersion(value, source) {
  const match = VERSION_PATTERN.exec(value);
  if (!match) {
    fail(`${source} must look like <major>.<two-digit-minor> (for example 1.00); got "${value}".`);
  }
  const major = Number(match[1]);
  const minor = Number(match[2]);
  return { major, minor, text: `${major}.${String(minor).padStart(2, "0")}` };
}

function compare(left, right) {
  return left.major - right.major || left.minor - right.minor;
}

function formatVersion(major, minor) {
  return `${major}.${String(minor).padStart(2, "0")}`;
}

function bumpMinor(version) {
  return version.minor === 99
    ? formatVersion(version.major + 1, 0)
    : formatVersion(version.major, version.minor + 1);
}

function bumpMajor(version) {
  return formatVersion(version.major + 1, 0);
}

function updateReadme(current, next) {
  const readme = readFileSync(readmePath, "utf8");
  const currentImage = `ghcr.io/coder02aniket/beam:${current}`;
  const nextImage = `ghcr.io/coder02aniket/beam:${next}`;
  const currentRow = `| \`${current}\` | ${RELEASE_ROW_SUFFIX} |`;
  const nextRow = `| \`${next}\` | ${RELEASE_ROW_SUFFIX} |`;
  const imageCount = readme.split(currentImage).length - 1;
  const rowCount = readme.split(currentRow).length - 1;

  if (imageCount < 2 || rowCount !== 1) {
    fail(
      `README.md did not contain the expected ${current} release references ` +
        `(image refs: ${imageCount}, tag table row: ${rowCount}). ` +
        "Update .github/scripts/release.mjs to match the README.",
    );
  }

  return readme.replaceAll(currentImage, nextImage).replace(currentRow, nextRow);
}

const [mode, ...args] = process.argv.slice(2);
const current = parseVersion(readFileSync(versionPath, "utf8").trim(), "VERSION");
let next = current;
let changed = false;
let updateLatest = "true";

if (mode === "branch") {
  // Publishing an ordinary push to main: use VERSION as-is.
} else if (mode === "tag") {
  const tag = args[0] ?? "";
  if (!tag.startsWith("v")) {
    fail(`Tag "${tag}" must start with "v" (for example v1.01).`);
  }
  next = parseVersion(tag.slice(1), `Tag "${tag}"`);
  if (compare(next, current) !== 0) {
    fail(
      `Tag "${tag}" does not match VERSION ${current.text} at this commit. ` +
        "Run the Publish container image workflow from main with a bump to advance VERSION and create the tag.",
    );
  }
  updateLatest = "false";
} else if (mode === "dispatch") {
  const bump = args[0] ?? "";
  const explicit = (args[1] ?? "").trim();

  if (explicit) {
    next = parseVersion(explicit, "version input");
    if (compare(next, current) <= 0) {
      fail(`version input ${explicit} must be newer than VERSION ${current.text}.`);
    }
  } else if (bump === "minor") {
    next = parseVersion(bumpMinor(current), "Next minor version");
  } else if (bump === "major") {
    next = parseVersion(bumpMajor(current), "Next major version");
  } else if (bump === "none") {
    next = current;
  } else {
    fail(`Unknown bump "${bump}". Choose minor, major, or none.`);
  }

  if (next.text !== current.text) {
    changed = true;
    const nextReadme = updateReadme(current.text, next.text);
    writeFileSync(versionPath, `${next.text}\n`);
    writeFileSync(readmePath, nextReadme);
  }
} else {
  fail(`Unknown mode "${mode}".`);
}

const outputs = [
  `version=${next.text}`,
  `previous=${current.text}`,
  `changed=${changed}`,
  `update_latest=${updateLatest}`,
];

if (process.env.GITHUB_OUTPUT) {
  appendFileSync(process.env.GITHUB_OUTPUT, `${outputs.join("\n")}\n`);
}

console.log(
  changed
    ? `Bumped release version ${current.text} -> ${next.text}.`
    : `Release version: ${next.text}${updateLatest === "true" ? " (will update latest)" : " (tag publish, latest unchanged)"}.`,
);
