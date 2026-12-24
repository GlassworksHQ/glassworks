"""The SDK reference generator (tools/shards/sdk_reference.py)."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import sdk_reference as ref  # noqa: E402

KOTLIN = '''
/** A [Thing] that [does][Thing.does] it. */
public interface Thing {
    /** Its id. */
    public val id: String

    /**
     * Makes an id from [name].
     */
    public fun objectId(name: String): String {
        val hidden = name
        return hidden
    }

    private fun secret() {}

    /** A kind of it. */
    public enum class Kind {
        /** The first. */
        ONE,

        /** The second. */
        TWO,
    }
}

/**
 * Options.
 *
 * @property wide How wide,
 *   in dp.
 */
public class Options(
    public val wide: Int? = null, // a note
    public val done: (Int) -> Unit = {},
) {
    init { require(wide != 0) }
}

/** Not public. */
internal class Hidden
'''


class Reference(unittest.TestCase):
    def test_reads_what_is_public_and_documented(self):
        thing, options = ref.parse(KOTLIN)
        self.assertEqual('A `Thing` that `does` it.', thing.doc)
        self.assertEqual(['val id: String', 'fun objectId(name: String): String', 'enum class Kind'], [m.signature for m in thing.members])
        self.assertEqual(['ONE', 'TWO'], [m.name for m in thing.members[2].members])
        self.assertEqual('class Options(val wide: Int? = null, val done: (Int) -> Unit = {})', options.signature)
        self.assertIn('- `wide`: How wide, in dp.', ref.render(options, 3))

    def test_the_real_sdk_is_all_there_and_the_committed_file_is_current(self):
        text = ref.reference()
        for expected in ('fun objectId(name: String): String', '#### ShardEvent.LanguageChanged', '#### Setting.EntityPicker', '`NOW_PLAYING`', 'fun take(): Boolean', '### SwitchEntity'):
            self.assertIn(expected, text)
        self.assertNotIn('ShardContext.Id', text)
        self.assertEqual(text, ref.OUT.read_text(encoding='utf-8'), 'run python3 tools/shards/sdk_reference.py')


if __name__ == '__main__':
    unittest.main()
