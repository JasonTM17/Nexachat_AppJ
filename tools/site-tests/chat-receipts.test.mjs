import test from 'node:test';
import assert from 'node:assert/strict';
import {
  buildReceiptDescriptor,
  mergeMemberWatermarks,
  updateMemberWatermark,
} from '../../site/social/chat/domain/receipts.js';
import { translate } from '../../site/social/chat/ui/labels.js';

const render = (lang, descriptor) => (
  descriptor ? translate(lang, descriptor.key, descriptor.vars) : null
);

test('receipt labels match the expected vi and en wording and keep legacy keys', () => {
  assert.equal(translate('vi', 'receiptSeenNames', { names: 'An, Bình' }), 'Đã xem: An, Bình');
  assert.equal(translate('en', 'receiptSeenNames', { names: 'An, Binh' }), 'Seen: An, Binh');
  assert.equal(translate('vi', 'receiptUnseenNames', { names: 'Chi' }), 'Chưa xem: Chi');
  assert.equal(translate('en', 'receiptUnseenNames', { names: 'Chi' }), 'Not seen: Chi');
  assert.equal(
    translate('vi', 'receiptSeenAndUnseen', { seen: 'An', unseen: 'Bình' }),
    'Đã xem: An · Chưa xem: Bình',
  );
  assert.equal(
    translate('en', 'receiptSeenAndUnseen', { seen: 'An', unseen: 'Binh' }),
    'Seen: An · Not seen: Binh',
  );
  assert.equal(translate('vi', 'receiptSeenBy', { name: 'An' }), 'An đã xem');
  assert.equal(translate('en', 'receiptSeenBy', { name: 'An' }), 'Seen by An');
  assert.equal(translate('vi', 'readTag'), 'Đã xem');
  assert.equal(translate('en', 'readTag'), 'Seen');
  assert.equal(translate('vi', 'deliveredTag'), 'Đã nhận');
  assert.equal(translate('en', 'deliveredTag'), 'Delivered');
  assert.equal(translate('vi', 'sentTag'), 'Đã gửi');
  assert.equal(translate('en', 'sentTag'), 'Sent');
});

test('buildReceiptDescriptor partitions visible group members and excludes hidden and self members', () => {
  const conv = {
    type: 'GROUP',
    members: [
      { userId: 'u-me', displayName: 'Me', lastReadSeq: 99 },
      { userId: 'u-an', displayName: 'An', lastReadSeq: 5 },
      { userId: 'u-binh', displayName: 'Bình', lastReadSeq: 4 },
      { userId: 'u-chi', displayName: 'Chi', lastReadSeq: 6 },
      { userId: 'u-hidden', displayName: 'Ẩn', lastReadSeq: null },
      { userId: 'u-absent', displayName: 'Vắng' },
    ],
  };
  const descriptor = buildReceiptDescriptor({
    conv, accountId: 'u-me', msgSeq: 5, convReadSeq: 0, convDeliveredSeq: 0, memberFallback: 'Thành viên',
  });
  assert.deepEqual(descriptor, {
    key: 'receiptSeenAndUnseen',
    vars: { seen: 'An, Chi', unseen: 'Bình' },
  });
  assert.equal(render('vi', descriptor), 'Đã xem: An, Chi · Chưa xem: Bình');
  assert.equal(render('en', descriptor), 'Seen: An, Chi · Not seen: Bình');
});

test('buildReceiptDescriptor resolves group name fallbacks and all-seen / all-unseen cases', () => {
  const allSeen = buildReceiptDescriptor({
    conv: {
      type: 'GROUP',
      members: [
        { userId: 'u-me', displayName: 'Me', lastReadSeq: 5 },
        { userId: 'u-an', displayName: '  An  ', lastReadSeq: 5 },
        { userId: 'u-noname', lastReadSeq: 8 },
        { userId: 'u-hidden', displayName: 'Ẩn', lastReadSeq: null },
      ],
    },
    accountId: 'u-me', msgSeq: 5, memberFallback: 'Member',
  });
  assert.deepEqual(allSeen, { key: 'receiptSeenNames', vars: { names: 'An, Member' } });

  const allSeenNoLabel = buildReceiptDescriptor({
    conv: {
      type: 'GROUP',
      members: [
        { userId: 'u-me', displayName: 'Me' },
        { userId: 'u-an', lastReadSeq: 5 },
      ],
    },
    accountId: 'u-me', msgSeq: 5,
  });
  assert.deepEqual(allSeenNoLabel, { key: 'receiptSeenNames', vars: { names: 'u-an' } });

  const allUnseen = buildReceiptDescriptor({
    conv: {
      type: 'GROUP',
      members: [
        { userId: 'u-an', displayName: 'An', lastReadSeq: 0 },
        { userId: 'u-binh', displayName: 'Bình', lastReadSeq: 4 },
        { userId: 'u-hidden', displayName: 'Ẩn', lastReadSeq: null },
      ],
    },
    accountId: 'u-me', msgSeq: 5,
  });
  assert.deepEqual(allUnseen, { key: 'receiptUnseenNames', vars: { names: 'An, Bình' } });
});

test('buildReceiptDescriptor falls back to aggregate labels when no group receipt is visible', () => {
  const legacyGroup = {
    type: 'GROUP',
    members: [
      { userId: 'u-me', displayName: 'Me' },
      { userId: 'u-an', displayName: 'An', lastReadSeq: null },
      { userId: 'u-binh', displayName: 'Bình' },
    ],
  };
  const noMembers = { type: 'GROUP' };
  for (const conv of [legacyGroup, noMembers, undefined]) {
    assert.deepEqual(
      buildReceiptDescriptor({ conv, accountId: 'u-me', msgSeq: 5, convReadSeq: 5, convDeliveredSeq: 0 }),
      { key: 'readTag', vars: {} },
    );
    assert.deepEqual(
      buildReceiptDescriptor({ conv, accountId: 'u-me', msgSeq: 5, convReadSeq: 4, convDeliveredSeq: 5 }),
      { key: 'deliveredTag', vars: {} },
    );
    assert.deepEqual(
      buildReceiptDescriptor({ conv, accountId: 'u-me', msgSeq: 5, convReadSeq: 4, convDeliveredSeq: 4 }),
      { key: 'sentTag', vars: {} },
    );
  }
  assert.equal(buildReceiptDescriptor({ conv: legacyGroup, accountId: 'u-me', msgSeq: null }), null);
  assert.equal(buildReceiptDescriptor({ conv: legacyGroup, accountId: 'u-me', msgSeq: undefined }), null);
});

test('buildReceiptDescriptor handles direct member watermarks and legacy direct rows', () => {
  const named = {
    type: 'DIRECT',
    members: [
      { userId: 'u-me', displayName: 'Me' },
      { userId: 'u-an', displayName: 'An', lastReadSeq: 5 },
    ],
  };
  assert.deepEqual(
    buildReceiptDescriptor({ conv: named, accountId: 'u-me', msgSeq: 5 }),
    { key: 'receiptSeenBy', vars: { name: 'An' } },
  );
  assert.equal(render('vi', buildReceiptDescriptor({ conv: named, accountId: 'u-me', msgSeq: 5 })), 'An đã xem');
  assert.equal(render('en', buildReceiptDescriptor({ conv: named, accountId: 'u-me', msgSeq: 5 })), 'Seen by An');

  const unnamed = {
    type: 'DIRECT',
    members: [
      { userId: 'u-me', displayName: 'Me' },
      { userId: 'u-an', lastReadSeq: 5 },
    ],
  };
  assert.deepEqual(
    buildReceiptDescriptor({ conv: unnamed, accountId: 'u-me', msgSeq: 5 }),
    { key: 'readTag', vars: {} },
  );

  const pending = {
    type: 'DIRECT',
    members: [
      { userId: 'u-me', displayName: 'Me' },
      { userId: 'u-an', displayName: 'An', lastReadSeq: 4, lastDeliveredSeq: 5 },
    ],
  };
  assert.deepEqual(
    buildReceiptDescriptor({ conv: pending, accountId: 'u-me', msgSeq: 5, convReadSeq: 4, convDeliveredSeq: 5 }),
    { key: 'deliveredTag', vars: {} },
  );

  const legacy = {
    type: 'DIRECT',
    members: [
      { userId: 'u-me', displayName: 'Me' },
      { userId: 'u-an', displayName: 'An' },
    ],
  };
  assert.deepEqual(
    buildReceiptDescriptor({ conv: legacy, accountId: 'u-me', msgSeq: 5, convReadSeq: 5 }),
    { key: 'readTag', vars: {} },
  );
  assert.deepEqual(
    buildReceiptDescriptor({ conv: legacy, accountId: 'u-me', msgSeq: 5, convReadSeq: 4 }),
    { key: 'sentTag', vars: {} },
  );
});

test('updateMemberWatermark advances only finite visible members monotonically and immutably', () => {
  const conv = {
    id: 'c-1',
    type: 'GROUP',
    members: [
      { userId: 'u-me', displayName: 'Me' },
      { userId: 'u-an', displayName: 'An', lastReadSeq: 3, lastDeliveredSeq: 3 },
      { userId: 'u-hidden', displayName: 'Ẩn', lastReadSeq: null, lastDeliveredSeq: null },
      { userId: 'u-absent', displayName: 'Vắng' },
    ],
  };
  const next = updateMemberWatermark(conv, {
    accountId: 'u-me', userId: 'u-an', field: 'lastReadSeq', upToSeq: 5,
  });
  assert.notEqual(next, conv);
  assert.notEqual(next.members, conv.members);
  assert.equal(next.members[1].lastReadSeq, 5);
  assert.equal(next.members[1].lastDeliveredSeq, 3);
  assert.equal(conv.members[1].lastReadSeq, 3);
  assert.equal(next.id, 'c-1');

  assert.equal(
    updateMemberWatermark(next, { accountId: 'u-me', userId: 'u-an', field: 'lastReadSeq', upToSeq: 4 }),
    next,
  );
  const delivered = updateMemberWatermark(next, {
    accountId: 'u-me', userId: 'u-an', field: 'lastDeliveredSeq', upToSeq: 9,
  });
  assert.equal(delivered.members[1].lastDeliveredSeq, 9);
  assert.equal(delivered.members[1].lastReadSeq, 5);

  for (const options of [
    { accountId: 'u-me', userId: 'u-hidden', field: 'lastReadSeq', upToSeq: 5 },
    { accountId: 'u-me', userId: 'u-absent', field: 'lastReadSeq', upToSeq: 5 },
    { accountId: 'u-me', userId: 'u-ghost', field: 'lastReadSeq', upToSeq: 5 },
    { accountId: 'u-me', userId: 'u-me', field: 'lastReadSeq', upToSeq: 5 },
    { accountId: 'u-me', userId: 'u-an', field: 'lastReadSeq', upToSeq: null },
    { accountId: 'u-me', userId: 'u-an', field: 'unknownField', upToSeq: 9 },
  ]) {
    assert.equal(updateMemberWatermark(conv, options), conv);
  }
});

test('mergeMemberWatermarks keeps higher visible values but honors hidden incoming values', () => {
  const previous = {
    id: 'c-1',
    type: 'GROUP',
    members: [
      { userId: 'u-an', displayName: 'An', lastReadSeq: 6, lastDeliveredSeq: 7 },
      { userId: 'u-binh', displayName: 'Bình', lastReadSeq: 2, lastDeliveredSeq: 2 },
      { userId: 'u-chi', displayName: 'Chi', lastReadSeq: 4 },
    ],
  };
  const incoming = {
    id: 'c-1',
    type: 'GROUP',
    title: 'Updated',
    members: [
      { userId: 'u-an', displayName: 'An', lastReadSeq: 5, lastDeliveredSeq: 7 },
      { userId: 'u-binh', displayName: 'Bình', lastReadSeq: 4, lastDeliveredSeq: 1 },
      { userId: 'u-chi', displayName: 'Chi', lastReadSeq: null },
      { userId: 'u-new', displayName: 'Mới', lastReadSeq: 1 },
    ],
  };
  const merged = mergeMemberWatermarks(previous, incoming);
  assert.notEqual(merged, incoming);
  assert.equal(merged.title, 'Updated');
  assert.equal(merged.members[0].lastReadSeq, 6);
  assert.equal(merged.members[0].lastDeliveredSeq, 7);
  assert.equal(merged.members[1].lastReadSeq, 4);
  assert.equal(merged.members[1].lastDeliveredSeq, 2);
  assert.equal(merged.members[2].lastReadSeq, null);
  assert.equal(merged.members[3].lastReadSeq, 1);
  assert.equal(incoming.members[0].lastReadSeq, 5);

  const newer = {
    ...incoming,
    members: incoming.members.map((member) => (
      member.userId === 'u-an' ? { ...member, lastReadSeq: 9 } : member
    )),
  };
  assert.equal(mergeMemberWatermarks(previous, newer).members[0].lastReadSeq, 9);
  assert.equal(mergeMemberWatermarks(undefined, incoming), incoming);
  const withoutMembers = { id: 'c-1', type: 'GROUP' };
  assert.equal(mergeMemberWatermarks(previous, withoutMembers), withoutMembers);
  const previousWithoutMembers = { id: 'c-1', type: 'GROUP' };
  assert.equal(mergeMemberWatermarks(previousWithoutMembers, incoming), incoming);
});
