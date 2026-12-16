import assert from 'node:assert/strict';
import test from 'node:test';
import { reviewedPackages } from './review-maven-licenses.mjs';

const coordinate = 'pkg:maven/com.revenuecat.purchases/purchases';
const entry = {
  change_type: 'added', manifest: 'settings.gradle.kts',
  package_url: coordinate + '@10.30.0?repository_url=https:%2F%2Fmaven-central.storage-download.googleapis.com%2Fmaven2',
  license: 'LicenseRef-bad-non-standard'
};

test('accept only the reviewed release, even when multiple versions appear', () => {
  assert.deepEqual(reviewedPackages([entry]), [coordinate]);
  for (const changed of [
    { package_url: entry.package_url.replace('10.30.0', '11.0.0') },
    { license: 'GPL-3.0-only' },
    { manifest: 'other.gradle.kts' },
    { package_url: entry.package_url.replace('googleapis.com', 'example.org') }
  ]) {
    assert.deepEqual(reviewedPackages([entry, { ...entry, ...changed }]), []);
  }
  assert.deepEqual(reviewedPackages([{ ...entry, change_type: 'removed' }]), []);
});
