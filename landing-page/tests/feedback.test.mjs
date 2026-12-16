import assert from 'node:assert/strict';
import test from 'node:test';
import { feedbackClientKey } from '../api/feedback.ts';

const socket = { remoteAddress: '192.0.2.1' };
const headers = {
  'x-vercel-forwarded-for': ' 192.0.2.2 ',
  'x-real-ip': '192.0.2.3',
  'x-forwarded-for': '192.0.2.4, 192.0.2.5',
};

test('direct connections ignore all forwarding headers', () => {
  assert.equal(feedbackClientKey({ headers, socket }, false), socket.remoteAddress);
  assert.equal(feedbackClientKey({ headers }, false), 'unknown-ip');
});

test('Vercel uses a single validated platform address', () => {
  assert.equal(feedbackClientKey({ headers, socket }, true), '192.0.2.2');
  for (const value of [undefined, '', 'invalid', ['192.0.2.3'], '192.0.2.1,192.0.2.3']) {
    const req = { headers: { ...headers, 'x-vercel-forwarded-for': value }, socket };
    assert.equal(feedbackClientKey(req, true), socket.remoteAddress);
  }
});
