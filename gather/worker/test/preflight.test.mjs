import { test } from 'node:test';
import assert from 'node:assert/strict';
import { aboutAnswers, verifyStorage } from '../preflight.mjs';
const defaults = {
  list: '',
  'dev-url': 'Public access via the r2.dev URL is disabled.',
  domain: 'There are no custom domains connected to this bucket.',
  lifecycle: 'name:     gather-expiry\nenabled:  Yes\nprefix:   (all prefixes)\naction:   Expire objects after 1 days',
};
const read =
  (overrides = {}) =>
  (command) =>
    ({ ...defaults, ...overrides })[command];
test('the upload deployment requires a private bucket and a one-day cleanup rule', () => {
  assert.doesNotThrow(() => verifyStorage(read()));
  for (const overrides of [
    { 'dev-url': 'Public access is enabled.' },
    { domain: 'example.com' },
    { lifecycle: defaults.lifecycle.replace('Yes', 'No') },
    { lifecycle: defaults.lifecycle.replace('(all prefixes)', 'test/') },
    { lifecycle: defaults.lifecycle.replace('1 days', '11 days') },
    { lifecycle: defaults.lifecycle.replace('Yes', 'No') + '\n\n' + defaults.lifecycle.replace('1 days', '5 days') },
    { lifecycle: 'unknown' },
  ])
    assert.throws(() => verifyStorage(read(overrides)));
});

test('it says plainly when only one of the two settings for answers by email is there', () => {
  const mail = ['RESEND_API_KEY', 'MAIL_KEY', 'RESEND_WEBHOOK_SECRET'];
  assert.equal(aboutAnswers(mail), 'Answers by email are off: neither MAIL_REPLY_DOMAIN nor RESEND_READ_KEY is set.');
  assert.match(aboutAnswers([...mail, 'MAIL_REPLY_DOMAIN']), /^ATTENTION: answers by email are OFF\. MAIL_REPLY_DOMAIN is set, but RESEND_READ_KEY is missing\./);
  assert.match(aboutAnswers([...mail, 'RESEND_READ_KEY']), /^ATTENTION: answers by email are OFF\. RESEND_READ_KEY is set, but MAIL_REPLY_DOMAIN is missing\./);
  assert.equal(aboutAnswers([...mail, 'RESEND_READ_KEY', 'MAIL_REPLY_DOMAIN']), 'Answers by email have all their settings.');
  assert.match(aboutAnswers(['RESEND_READ_KEY', 'MAIL_REPLY_DOMAIN', 'MAIL_KEY']), /^ATTENTION: .* Missing: RESEND_API_KEY, RESEND_WEBHOOK_SECRET\.$/);
  assert.match(aboutAnswers(null), /^Could not see which secrets are set/);
});
