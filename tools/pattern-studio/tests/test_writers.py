import json
import sys
import unittest
from pathlib import Path

STUDIO_DIR = Path(__file__).resolve().parents[1]
if str(STUDIO_DIR) not in sys.path:
    sys.path.insert(0, str(STUDIO_DIR))

from core.writers.actions_java import apply_actions_java, edit_actions_java
from core.writers.actions_kt import apply_actions_kt, edit_actions_kt
from core.writers.lang_flatten import apply_lang_flatten, find_block_span
from core.writers.lang_json import apply_lang_json
from core.writers.tags_kt import apply_tags_kt, remove_tags_kt


class WritersTests(unittest.TestCase):
    def test_actions_kt_multiline_and_import(self) -> None:
        src = (
            "package cn.xm1221.demo.registry\n\n"
            "import at.petrak.hexcasting.api.casting.math.HexDir\n"
            "import cn.xm1221.demo.actions.OpAlpha\n\n"
            "object DemoActions {\n"
            '    val ALPHA = make("alpha", HexDir.EAST,\n'
            '        "qaq", OpAlpha())\n\n'
            "    private fun make(name: String, dir: HexDir, sig: String, action: Action) = Unit\n"
            "}\n"
        )
        out = apply_actions_kt(
            src,
            pattern_id="sub/beta",
            const_name="SUB_BETA",
            start_dir="NORTH_EAST",
            signature="wed",
            op_expr="OpBeta()",
            op_import="cn.xm1221.demo.actions.OpBeta",
        )
        self.assertIn("import cn.xm1221.demo.actions.OpBeta\n", out)
        self.assertIn('    val SUB_BETA = make("sub/beta", HexDir.NORTH_EAST, "wed", OpBeta())', out)
        # Must appear after closing paren of ALPHA's multiline make
        self.assertLess(out.index('"qaq", OpAlpha())'), out.index("val SUB_BETA ="))

        with self.assertRaises(ValueError):
            apply_actions_kt(
                out,
                pattern_id="sub/beta",
                const_name="OTHER",
                start_dir="EAST",
                signature="q",
                op_expr="OpBeta()",
            )

    def test_actions_java_helper_and_empty_init(self) -> None:
        helper_src = (
            "package cn.xm1221.miehex.registry;\n\n"
            "import at.petrak.hexcasting.api.casting.math.HexDir;\n\n"
            "public class ActionRegisry {\n"
            "    public static void init(MiehexRegisterer registerer) {\n"
            '        ActionRegistryHelper.register(registerer, "quine","qqq", HexDir.EAST, new OpQuine());\n'
            "    }\n"
            "}\n"
        )
        out1 = apply_actions_java(
            helper_src,
            style="java-helper",
            pattern_id="test_op",
            start_dir="WEST",
            signature="qaq",
            op_expr="new OpTest()",
            op_import="cn.xm1221.miehex.actions.OpTest",
        )
        self.assertIn("import cn.xm1221.miehex.actions.OpTest;", out1)
        self.assertIn('ActionRegistryHelper.register(registerer, "test_op", "qaq", HexDir.WEST, new OpTest());', out1)

        empty_init_src = (
            "package cn.xm1221.AlmightlyStaff;\n\n"
            "public class AlmightlyStaffActions {\n"
            "        public static void init(){\n\n\n"
            "        }\n"
            "}\n"
        )
        out2 = apply_actions_java(
            empty_init_src,
            style="java-register",
            pattern_id="staff_cast",
            start_dir="NORTH_EAST",
            signature="wed",
            op_expr="new OpStaffCast()",
        )
        self.assertIn('            register("staff_cast", "wed", HexDir.NORTH_EAST, new OpStaffCast());', out2)

    def test_lang_json_preserves_valid_json(self) -> None:
        src = (
            '{\r\n'
            '  "hexcasting.action.demo:first": "First Action",\r\n'
            '  "demo.page.first": "First desc.",\r\n'
            '  "demo.other": "Trailing no comma"\r\n'
            '}\r\n'
        )
        out = apply_lang_json(
            src,
            action_key="hexcasting.action.demo:second",
            action_name="Second Action",
            page_key="demo.page.second",
            page_text="Second desc.",
            modid="demo",
        )
        parsed = json.loads(out)
        self.assertEqual(parsed["hexcasting.action.demo:second"], "Second Action")
        self.assertEqual(parsed["demo.page.second"], "Second desc.")
        self.assertIn("\r\n", out)

        # Anchor at EOF without trailing comma
        src_eof = '{\n  "hexcasting.action.demo:first": "First Action"\n}'
        out_eof = apply_lang_json(
            src_eof,
            action_key="hexcasting.action.demo:second",
            action_name="Second",
            modid="demo",
        )
        parsed_eof = json.loads(out_eof)
        self.assertEqual(parsed_eof["hexcasting.action.demo:second"], "Second")

    def test_lang_flatten_json5(self) -> None:
        src = (
            "{\n"
            "  hexconstruct: {\n"
            "    book: {\n"
            "      page: {\n"
            '        assemble: "Assemble desc"\n'  # intentionally no trailing comma
            "      },\n"
            "    },\n"
            "  },\n"
            "  hexcasting: {\n"
            "    action: {\n"
            '      "hexconstruct:": {\n'
            '        assemble: "Assemble Construct",\n'
            "      },\n"
            "    },\n"
            "  },\n"
            "}\n"
        )
        out, snips = apply_lang_flatten(
            src,
            modid="hexconstruct",
            pattern_id="self/ping",
            action_name="Ping Self",
            page_key="hexconstruct.book.page.self/ping",
            page_text="Ping description.",
        )
        self.assertEqual(snips, [])
        self.assertIn('"self/ping": "Ping Self",', out)
        self.assertIn('"self/ping": "Ping description.",', out)
        self.assertIn('assemble: "Assemble desc",', out)
        self.assertEqual(out.count("{"), out.count("}"))
        self.assertIsNotNone(find_block_span(out, ["hexcasting", "action", "hexconstruct:"]))

        # Missing page block produces snippet without failing action insert
        out2, snips2 = apply_lang_flatten(
            src,
            modid="hexconstruct",
            pattern_id="x",
            action_name="Action X",
            page_key="hexconstruct.missing.x",
            page_text="Desc X",
        )
        self.assertEqual(len(snips2), 1)
        self.assertIn('x: "Action X",', out2)

    def test_tags_kt(self) -> None:
        src_nonempty = (
            "package cn.xm1221.demo.datagen\n\n"
            "class DemoActionTags {\n"
            "    override fun addTags() {\n"
            "        for (entry in arrayOf(\n"
            "            DemoActions.ALPHA,\n"
            "        )) {\n"
            "        }\n"
            "    }\n"
            "}\n"
        )
        out1 = apply_tags_kt(
            src_nonempty,
            actions_class="DemoActions",
            actions_package="cn.xm1221.demo.registry",
            const_name="BETA",
        )
        self.assertIn("import cn.xm1221.demo.registry.DemoActions", out1)
        self.assertIn("            DemoActions.BETA,", out1)

        src_empty = (
            "package cn.xm1221.demo.datagen\n\n"
            "class DemoActionTags {\n"
            "    override fun addTags() {\n"
            "        for (entry in arrayOf<RegistrarEntry<ActionRegistryEntry>>()) {\n"
            "        }\n"
            "    }\n"
            "}\n"
        )
        out2 = apply_tags_kt(
            src_empty,
            actions_class="DemoActions",
            actions_package=None,
            const_name="BETA",
        )
        self.assertIn("DemoActions.BETA,", out2)

    def test_edit_writers_and_upsert_and_remove_tags(self) -> None:
        kt_src = (
            "package demo.registry\n\n"
            "import at.petrak.hexcasting.api.casting.math.HexDir\n\n"
            "object DemoActions {\n"
            '    val ALPHA = make("alpha", HexDir.EAST,\n'
            '        "qaq", OpAlpha())\n'
            '    val BETA = make("beta", HexDir.WEST, "waaw", OpBeta())\n'
            "}\n"
        )
        kt_edited = edit_actions_kt(
            kt_src,
            original_id="alpha",
            pattern_id="alpha",
            const_name="ALPHA",
            start_dir="NORTH_EAST",
            signature="qae",
            op_expr="OpAlphaV2()",
        )
        self.assertIn('val ALPHA = make("alpha", HexDir.NORTH_EAST,\n        "qae", OpAlphaV2())', kt_edited)
        self.assertIn('val BETA = make("beta", HexDir.WEST, "waaw", OpBeta())', kt_edited)

        java_src = (
            "package demo;\n"
            "public class Reg {\n"
            "  public static void init(R r) {\n"
            '    ActionRegistryHelper.register(r, "alpha", "qaq", HexDir.EAST, new OpAlpha().get());\n'
            "  }\n"
            "}\n"
        )
        java_edited = edit_actions_java(
            java_src,
            style="java-helper",
            original_id="alpha",
            pattern_id="alpha",
            start_dir="SOUTH_WEST",
            signature="wed",
            op_expr="new OpAlphaV2()",
        )
        self.assertIn('ActionRegistryHelper.register(r, "alpha", "wed", HexDir.SOUTH_WEST, new OpAlphaV2());', java_edited)

        json_src = '{\n  "hexcasting.action.demo:alpha": "Old Alpha",\n  "demo.page.alpha": "Old desc"\n}\n'
        json_up = apply_lang_json(
            json_src,
            action_key="hexcasting.action.demo:alpha",
            action_name="New Alpha",
            page_key="demo.page.alpha",
            page_text="New desc",
            modid="demo",
            upsert=True,
        )
        self.assertEqual(json.loads(json_up)["hexcasting.action.demo:alpha"], "New Alpha")
        self.assertEqual(json.loads(json_up)["demo.page.alpha"], "New desc")

        flat_src = (
            "{\n"
            "  demo: { book: { page: {\n"
            '    alpha: "Old desc",\n'
            "  } } },\n"
            '  hexcasting: { action: { "demo:": {\n'
            '    alpha: "Old Alpha",\n'
            "  } } },\n"
            "}\n"
        )
        flat_up, snips = apply_lang_flatten(
            flat_src,
            modid="demo",
            pattern_id="alpha",
            action_name="New Alpha",
            page_key="demo.book.page.alpha",
            page_text="New desc",
            upsert=True,
        )
        self.assertEqual(snips, [])
        self.assertIn('alpha: "New Alpha",', flat_up)
        self.assertIn('alpha: "New desc",', flat_up)

        tags_src = (
            "class DemoTags {\n"
            "    fun addTags() {\n"
            "        for (entry in arrayOf(\n"
            "            DemoActions.ALPHA,\n"
            "            DemoActions.BETA,\n"
            "        )) {}\n"
            "    }\n"
            "}\n"
        )
        tags_removed = remove_tags_kt(tags_src, actions_class="DemoActions", const_name="ALPHA")
        self.assertNotIn("DemoActions.ALPHA", tags_removed)
        self.assertIn("DemoActions.BETA", tags_removed)


if __name__ == "__main__":
    unittest.main()
