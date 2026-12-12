# SPDX-License-Identifier: MIT
"""Read the cells of an .xlsx workbook with the standard library only.

The data tools must run on the measurement machine with nothing but Python
installed, so the workbook is read as what it is: a zip archive of XML parts.
Only what the retail workbooks use is supported -- shared strings, inline
numbers, one header row per sheet -- and anything else is refused rather
than guessed at.
"""

import datetime
import re
import xml.etree.ElementTree as ET
import zipfile

NS = "{http://schemas.openxmlformats.org/spreadsheetml/2006/main}"
REL_NS = "{http://schemas.openxmlformats.org/officeDocument/2006/relationships}"
EXCEL_EPOCH = datetime.datetime(1899, 12, 30)
COLUMN = re.compile(r"([A-Z]+)")


def _column_index(ref):
    letters = COLUMN.match(ref).group(1)
    index = 0
    for ch in letters:
        index = index * 26 + (ord(ch) - ord("A") + 1)
    return index - 1


def _shared_strings(archive):
    try:
        data = archive.read("xl/sharedStrings.xml")
    except KeyError:
        return []
    strings = []
    for si in ET.fromstring(data).iter(NS + "si"):
        strings.append("".join(t.text or "" for t in si.iter(NS + "t")))
    return strings


def _sheet_targets(archive):
    workbook = ET.fromstring(archive.read("xl/workbook.xml"))
    rels = ET.fromstring(archive.read("xl/_rels/workbook.xml.rels"))
    target_by_id = {r.get("Id"): r.get("Target") for r in rels}
    sheets = []
    for sheet in workbook.iter(NS + "sheet"):
        target = target_by_id[sheet.get(REL_NS + "id")]
        sheets.append((sheet.get("name"), "xl/" + target.lstrip("/").replace("xl/", "", 1)))
    return sheets


def excel_serial_to_minute(serial):
    """An Excel date serial, rounded to the nearest minute (the files store minutes)."""
    moment = EXCEL_EPOCH + datetime.timedelta(days=float(serial))
    return (moment + datetime.timedelta(seconds=30)).replace(second=0, microsecond=0)


def read_rows(path):
    """Yields (sheet name, row number, list of cell values) for every row of every sheet.

    A cell value is a str for a shared or inline string, a str holding the
    literal number for a numeric cell (so "85048" and the string "85048" read
    the same), or None for a missing cell.
    """
    with zipfile.ZipFile(path) as archive:
        strings = _shared_strings(archive)
        for name, part in _sheet_targets(archive):
            with archive.open(part) as stream:
                for _, element in ET.iterparse(stream, events=("end",)):
                    if element.tag != NS + "row":
                        continue
                    values = []
                    for cell in element.iter(NS + "c"):
                        col = _column_index(cell.get("r"))
                        while len(values) < col:
                            values.append(None)
                        kind = cell.get("t")
                        v = cell.find(NS + "v")
                        if kind == "s":
                            values.append(strings[int(v.text)])
                        elif kind == "inlineStr":
                            values.append("".join(t.text or "" for t in cell.iter(NS + "t")))
                        elif kind in (None, "n"):
                            values.append(None if v is None else v.text)
                        elif kind == "str":
                            values.append(None if v is None else v.text)
                        else:
                            raise ValueError(f"{path}: sheet {name}, cell {cell.get('r')}: "
                                             f"unsupported cell type {kind!r}")
                    yield name, int(element.get("r")), values
                    element.clear()
