import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

// dependency-review-action v5 compares package names without versions.
// Only emit a name when *all* additions match reviewed Maven metadata.
const central = 'https://maven-central.storage-download.googleapis.com/maven2';
const google = 'https://dl.google.com/dl/android/maven2';
const nonstandard = 'LicenseRef-bad-non-standard';
const reviewed = new Map();
function record(name, version, license, repository = central) {
  reviewed.set('pkg:maven/' + name, { version, license, repository });
}

// Maven Central publishes these SDK artifacts under MIT.
record('com.revenuecat.purchases/purchases', '10.30.0', nonstandard);
for (const module of ['core', 'kn-core', 'mappings', 'models']) {
  for (const suffix of ['', '-android', '-iosarm64', '-iossimulatorarm64']) {
    if (module === 'kn-core' && suffix === '-android') continue;
    record('com.revenuecat.purchases/purchases-kmp-' + module + suffix, '3.16.1', nonstandard);
  }
}
// Test tools only. JUnit publishes the BOM and platform under EPL-2.0.
record('org.junit/junit-bom', '5.13.3', nonstandard);
for (const artifact of ['commons', 'engine', 'launcher']) {
  record('org.junit.platform/junit-platform-' + artifact, '1.13.3', 'EPL-2.0');
}
// AGP's build-time compiler has the same composite license as 32.3.1.
record('com.android.tools.external.com-intellij/kotlin-compiler', '32.4.1',
  'Apache-2.0 AND BSD-3-Clause AND ECL-2.0', google);

export function reviewedPackages(changes) {
  const eligible = new Set();
  const blocked = new Set();
  for (const change of changes) {
    if (change.change_type !== 'added') continue;
    const [path, query] = (change.package_url || '').split('?');
    const [name, version] = decodeURIComponent(path).split('@');
    const key = name.toLowerCase();
    const rule = reviewed.get(key);
    if (!rule) continue;
    if (change.manifest === 'settings.gradle.kts' && change.license === rule.license &&
        path === key + '@' + rule.version && version === rule.version &&
        new URLSearchParams(query).get('repository_url') === rule.repository) {
      eligible.add(key);
    } else {
      blocked.add(key);
    }
  }
  return [...eligible].filter(name => !blocked.has(name));
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  const pages = JSON.parse(readFileSync(0, 'utf8'));
  console.log('packages=' + reviewedPackages(pages.flat()).join(','));
}
