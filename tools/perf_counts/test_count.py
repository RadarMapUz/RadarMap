import unittest

from count import count

SAMPLE = """<?xml version="1.0"?>
<trace-query-result><node xpath="x">
<schema name="os-signpost">
<col><mnemonic>time</mnemonic></col><col><mnemonic>event-type</mnemonic></col>
<col><mnemonic>name</mnemonic></col><col><mnemonic>subsystem</mnemonic></col>
<col><mnemonic>category</mnemonic></col>
</schema>
<row><event-time id="1" fmt="00:01">1</event-time><event-type id="2" fmt="Event">Event</event-type>
<string id="3" fmt="speedHUD">speedHUD</string><subsystem id="4" fmt="uz.radarmap.ios">uz.radarmap.ios</subsystem>
<category id="5" fmt="perf">perf</category></row>
<row><event-time id="6" fmt="00:02">2</event-time><event-type ref="2"/><string ref="3"/><subsystem ref="4"/><category ref="5"/></row>
<row><event-time id="7" fmt="00:03">3</event-time><event-type id="8" fmt="Begin">Begin</event-type>
<string id="9" fmt="handleLocation">handleLocation</string><subsystem ref="4"/><category ref="5"/></row>
<row><event-time id="10" fmt="00:04">4</event-time><event-type id="11" fmt="End">End</event-type>
<string ref="9"/><subsystem ref="4"/><category ref="5"/></row>
<row><event-time id="12" fmt="00:05">5</event-time><event-type ref="2"/><string id="13" fmt="Map apply">x</string>
<subsystem id="14" fmt="uz.radarmap">uz.radarmap</subsystem><category id="15" fmt="MapPerformance">m</category></row>
</node></trace-query-result>"""


class CountTest(unittest.TestCase):
    def test_refs_resolve_and_only_perf_category_counts(self):
        counts = count(SAMPLE)
        self.assertEqual(counts["speedHUD"], 2)
        self.assertEqual(counts["handleLocation"], 1, "интервал — по началу, конец не считается")
        self.assertNotIn("Map apply", counts)


if __name__ == "__main__":
    unittest.main()
