import { describe, expect, it } from 'vitest';
import { className, problem, project, TEMPLATES, type Options, type Template } from '../src/project.ts';

const options: Options = { id: 'doorbell', name: 'Door bell', publisher: 'Ada', pkg: 'com.ada.doorbell', template: 'card' };
const text = (files: Map<string, Uint8Array>, path: string) => (files.has(path) ? Buffer.from(files.get(path)!).toString('utf8') : undefined) ?? expect.fail(`no ${path} in ${[...files.keys()].join('\n')}`);

describe('a new shard', () => {
  it.each(Object.keys(TEMPLATES) as Template[])('has everything it needs, from %s', (template) => {
    const files = project({ ...options, template });
    for (const path of [
      'build.gradle.kts', 'settings.gradle.kts', 'gradlew', 'gradle/wrapper/gradle-wrapper.jar', '.gitignore', '.github/workflows/shard.yml',
      'AGENTS.md', 'CLAUDE.md', '.claude/skills/glassworks-shard/SKILL.md', 'src/main/shard/icon.svg', 'src/main/shard/listing.json', 'src/main/shard/words/en.json',
      'src/main/kotlin/com/ada/doorbell/DoorBellShard.kt', 'src/test/kotlin/com/ada/doorbell/DoorBellShardTest.kt',
    ]) text(files, path);
    for (const [path, body] of files) {
      expect(path).not.toMatch(/__|\\/);
      if (!path.endsWith('.jar')) expect(Buffer.from(body).toString('utf8'), path).not.toMatch(/@@[A-Z]+@@/);
      if (path.endsWith('.json')) JSON.parse(Buffer.from(body).toString('utf8'));
    }
    expect(text(files, 'build.gradle.kts')).toContain('main = "com.ada.doorbell.DoorBellShard"');
  });

  it('keeps every word the code asks for in en.json', () => {
    for (const template of Object.keys(TEMPLATES) as Template[]) {
      const files = project({ ...options, template });
      const words = Object.keys(JSON.parse(text(files, 'src/main/shard/words/en.json')) as object);
      const code = text(files, 'src/main/kotlin/com/ada/doorbell/DoorBellShard.kt');
      expect(words.filter((w) => !code.includes(`"${w}"`)), template).toEqual([]);
    }
  });

  it("puts names in Kotlin and JSON without breaking out of either", () => {
    const files = project({ ...options, name: 'A "$bell" \\ x', publisher: 'O"Hara' });
    expect(text(files, 'build.gradle.kts')).toContain('name = "A \\"\\$bell\\" \\\\ x"');
    expect(text(files, 'build.gradle.kts')).toContain('publisher = "O\\"Hara"');
  });

  it('refuses what a panel would, in words', () => {
    expect(problem(options)).toBeUndefined();
    for (const bad of [
      { id: 'Door' }, { id: 'd' }, { id: 'door_bell' }, { id: 'x'.repeat(33) }, { name: '' }, { name: 'x'.repeat(41) }, { name: 'two\nlines' }, { publisher: ' x' },
      { publisher: 'Glassworks' }, { pkg: 'doorbell' }, { pkg: 'com.new.bell' }, { pkg: 'com.final.bell' }, { pkg: 'com.native.bell' }, { pkg: 'dev.glassworks.shard.x' }, { pkg: '../../x' }, { template: 'constructor' as Template },
    ]) expect(problem({ ...options, ...bad }), JSON.stringify(bad)).toBeTypeOf('string');
    expect(() => project({ ...options, id: '../x' })).toThrow(/id/);
  });

  it('names its class after it', () => {
    expect(className({ id: 'x1', name: 'Door bell 2' })).toBe('DoorBell2Shard');
    expect(className({ id: 'x1', name: 'Übersicht' })).toBe('UbersichtShard');
    expect(className({ id: 'clock', name: '時計' })).toBe('ClockShard');
    expect(className({ id: 'x1', name: 'My Shard' })).toBe('MyShard');
  });
});
