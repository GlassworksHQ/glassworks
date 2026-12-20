import assert from 'node:assert/strict';
import test from 'node:test';
import { EXPECTED_TEMPLATE_COUNT, assertTemplateCount, moreLinkTemplate } from '../fullcalendar-locales.mjs';

test('accepts string concatenation and single-interpolation template literals', () => {
  assert.equal(moreLinkTemplate('{code:"x",moreLinkText:e=>"+"+e+" more"}'), '+{n} more');
  assert.equal(moreLinkTemplate('{code:"x",moreLinkText:e=>"+"+e,noEventsText:"none"}'), '+{n}');
  assert.equal(moreLinkTemplate('{code:"az",moreLinkText:e=>"+ daha çox "+e}'), '+ daha çox {n}');
  assert.equal(moreLinkTemplate('{code:"fa",moreLinkText:e=>"+"+e+" بیشتر"}'), '+{n} بیشتر');
  assert.equal(moreLinkTemplate('{code:"ja",moreLinkText:e=>"他 "+e+" 件"}'), '他 {n} 件');
  assert.equal(moreLinkTemplate('{code:"zh-cn",moreLinkText:e=>"另外 "+e+" 个"}'), '另外 {n} 个');
  assert.equal(moreLinkTemplate('{code:"x",moreLinkText:e=>"+"+e+", more"}'), '+{n}, more');
  assert.equal(moreLinkTemplate('{code:"ko",moreLinkText:e=>`+${e}개 더보기`,noEventsText:"none"}'), '+{n}개 더보기');
  assert.equal(moreLinkTemplate('{code:"en",moreLinkText:"more"}'), undefined);
  assert.equal(moreLinkTemplate('{code:"en",moreLinkText:"more",extra:{moreLinkText:e=>"+"+e+" more"}}'), undefined);
  assert.equal(moreLinkTemplate('{code:"xx",noEventsText:"none"}'), undefined);
});

test('rejects unsupported arrow expressions, trailing code, and escapes', () => {
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:e=>e===1?"one":"many"}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:e=>e>1?e+" more":"1 more"}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:e=>e.toLocaleString()}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:e=>{return "+"+e}}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:e=>`+${e}`+" more"}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:e=>`+${e}\\u00a0more`}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:e=>`+${e} ${e}`}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:e=>"+"+e+" ("+e+")"}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:e=>e+e+" more"}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText(e){return "+"+e}}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:"more"+"!"}'));
  assert.throws(() => moreLinkTemplate('{code:"x",moreLinkText:null,extra:{moreLinkText:e=>"+"+e}}'));
});

test('assertTemplateCount enforces exactly 35 templates', () => {
  const mk = (n) => Object.fromEntries(Array.from({ length: n }, (_, i) => [`l${i}`, { moreLinkTemplate: '+{n}' }]));
  assert.equal(EXPECTED_TEMPLATE_COUNT, 35);
  assert.equal(assertTemplateCount(mk(35)), 35);
  assert.throws(() => assertTemplateCount(mk(34)));
  assert.throws(() => assertTemplateCount(mk(36)));
});
