// What a kernel module asks the kernel for and gives back when it is unloaded (#5751): our boot file unloads Dahua's
// lamydriver.ko, and one that leaves something behind can take the kernel down. Read from its symbol table, never run.
import { names, release as versionOf } from './clean';

const dec = new TextDecoder('latin1');
/** Dahua's driver has 50 sections and 1,352 symbols with at most 47 characters. */
const MOST = { sections: 1024, symbols: 50_000, name: 256, info: 64 * 1024 };

export interface ModuleLook { needs: ReadonlySet<string>; has: ReadonlySet<string>; info: ReadonlyMap<string, string> }

/** An arm64 module (ELF64, little endian). Throws on anything else. */
export function lookAtModule(d: Uint8Array): ModuleLook {
  const v = new DataView(d.buffer, d.byteOffset, d.byteLength);
  if (d.length < 64 || v.getUint32(0, false) !== 0x7f454c46 || d[4] !== 2 || d[5] !== 1) throw new Error('no 64-bit ELF file');
  const big = (at: number) => Number(v.getBigUint64(at, true));
  const at = big(40), step = v.getUint16(58, true), count = v.getUint16(60, true);
  if (step < 64 || at + step * count > d.length) throw new Error('its section table is damaged');
  if (count > MOST.sections) throw new Error('it has too many sections');
  const sections = Array.from({ length: count }, (_, i) => {
    const s = at + i * step, type = v.getUint32(s + 4, true), from = big(s + 24), size = big(s + 32);
    return { type, name: v.getUint32(s, true), link: v.getUint32(s + 40, true), data: type === 8 || from + size > d.length ? new Uint8Array(0) : d.subarray(from, from + size) };
  });
  const text = (table: Uint8Array | undefined, from: number) => { const s = table?.subarray(from, from + MOST.name), end = s?.indexOf(0) ?? -1; return s && end >= 0 ? dec.decode(s.subarray(0, end)) : ''; };
  const labels = sections[v.getUint16(62, true)]?.data;
  const needs = new Set<string>(), has = new Set<string>();
  // a module has one of each
  const s = sections.find((x) => x.type === 2), notes = sections.find((x) => text(labels, x.name) === '.modinfo');
  if (s) {
    if (s.data.length > 24 * MOST.symbols) throw new Error('it has too many symbols');
    const sv = new DataView(s.data.buffer, s.data.byteOffset, s.data.byteLength);
    for (let o = 0; o + 24 <= s.data.length; o += 24) {
      const symbol = text(sections[s.link]?.data, sv.getUint32(o, true));
      if (symbol) (sv.getUint16(o + 6, true) ? has : needs).add(symbol);
    }
  }
  if (!needs.size) throw new Error('it has no symbol table');
  const info = new Map<string, string>();
  for (const line of dec.decode(notes?.data.subarray(0, MOST.info)).split('\0')) { const eq = line.indexOf('='); if (eq > 0 && !info.has(line.slice(0, eq))) info.set(line.slice(0, eq), line.slice(eq + 1)); }
  return { needs, has, info };
}

/** What is taken, and any of what gives it back. `devm_…` gives back by itself, so it isn't here. */
const PAIRS: readonly [string, readonly string[], readonly string[]][] = [
  ['pm_notifier', ['register_pm_notifier'], ['unregister_pm_notifier']], ['reboot_notifier', ['register_reboot_notifier'], ['unregister_reboot_notifier']], ['misc', ['misc_register'], ['misc_deregister']],
  ['irq', ['request_threaded_irq', 'request_any_context_irq'], ['free_irq']], ['timer', ['mod_timer', 'add_timer'], ['del_timer', 'del_timer_sync']],
  ['work', ['queue_delayed_work_on', 'queue_work_on'], ['cancel_delayed_work_sync', 'cancel_work_sync', 'cancel_delayed_work', 'flush_work', 'flush_workqueue', 'destroy_workqueue']],
  ['thread', ['kthread_create_on_node'], ['kthread_stop']], ['input', ['input_register_device'], ['input_unregister_device']], ['platform_driver', ['__platform_driver_register'], ['platform_driver_unregister']],
  ['i2c_driver', ['i2c_register_driver'], ['i2c_del_driver']], ['proc', ['proc_create_data', 'proc_mkdir'], ['remove_proc_entry', 'proc_remove', 'remove_proc_subtree']], ['gpio', ['gpio_request', 'gpio_request_one'], ['gpio_free']], ['class', ['__class_create'], ['class_destroy']],
  ['cdev', ['cdev_add'], ['cdev_del']], ['hrtimer', ['hrtimer_start_range_ns'], ['hrtimer_cancel']], ['sysfs', ['sysfs_create_group', 'sysfs_create_file_ns'], ['sysfs_remove_group', 'sysfs_remove_file_ns']],
];

/** `release`: the panel's kernel, which the module should be made for. */
export function moduleLine(d: Uint8Array, release?: string): string {
  const { needs, has, info } = lookAtModule(d);
  const uneven: string[] = [];
  let even = 0;
  for (const [what, take, give] of PAIRS) if (take.some((n) => needs.has(n))) { if (give.some((n) => needs.has(n))) even++; else uneven.push(what); }
  const dogs = [...needs, ...has].filter((n) => /watchdog|wdt/i.test(n)).slice(0, 6);
  const [made = '', ...kinds] = (info.get('vermagic') ?? '').slice(0, 200).split(' '), depends = info.get('depends')?.slice(0, 1000);
  const other = made ? [versionOf(made), ...kinds.filter((k) => ['SMP', 'preempt', 'mod_unload', 'modversions', 'aarch64'].includes(k))].join(' ') : 'an unknown kernel';
  return `for ${release && made === release ? 'this kernel' : other}${depends ? `, depends on ${names(depends.split(','))}` : ''}, cleanup ${has.has('cleanup_module') ? 'yes' : 'NO'}, never gives back: ${uneven.join(' ') || 'nothing'} (${even} others it does), watchdog names: ${names(dogs)}`;
}
