import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ProbeLog, statisticsLogs } from '../lib/capturelog.mjs';

test('a late pulse answer names the original batch once, even after the queue advances', () => {
  const log = new ProbeLog();
  const late = { id: 'p1', result: { lockPulse: { before: { opacity: 0.2 } } } };
  log.request('p1', { id: 'b001' });
  log.request('p2', { id: 'b002' });
  assert.equal(log.answer(late), '  b001 web: lock probe {"before":{"opacity":0.2}}');
  assert.equal(log.answer(late), undefined);
  assert.equal(log.answer({ id: 'p2', error: 'timeout' }), undefined);
  assert.equal(log.answer({ ...late, id: 'p2' }), undefined);
});

test('a retained statistics axis names the fixture and width of its section, even in a reordered batch', () => {
  const sections = [{ case: 's-statistics-graph-period-auto', width: 672 }, { case: 's-statistics-graph-period-hour', width: 498 }];
  const axis = { gridLeftCss: 25.5, tickXCss: [17.5, 25.5], fontsReady: false };
  const charts = [{ section: 1, w: 697, axis }, { section: 0, w: 958 }];
  assert.deepEqual(statisticsLogs('b540', sections, charts), [
    '  b540 vitro: w498/s-statistics-graph-period-hour statistics axis {"widthPx":697,"gridLeftCss":25.5,"tickXCss":[17.5,25.5],"fontsReady":false}',
  ]);
  assert.deepEqual(statisticsLogs('b540', null, charts), []);
});
