#!/usr/bin/env python3
"""
Single A4 sheet with 4 ArUco markers at fixed, known positions (work mat).

  python make_marker_sheet_a4.py      ->  marker_sheet_a4.pdf + marker_sheet_params.json

Put the part in the empty middle. PRINT AT 100% and check the 100 mm bar with calipers.
Sheet coordinates: origin = top-left corner of the A4 page, x to the right, y down, in mm.
"""
import json
import cv2
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

DICT_NAME = "DICT_4X4_50"
MARKER_MM = 25.0
EDGE_MM = 9.0                      # white gap between page edge and marker (printer-safe)
IDS = {"TL": 44, "TR": 45, "BR": 46, "BL": 47}
PAGE_W, PAGE_H = 210.0, 297.0
MM = 72.0 / 25.4

dictionary = cv2.aruco.getPredefinedDictionary(getattr(cv2.aruco, DICT_NAME))

POS = {  # top-left corner of each marker, sheet mm
    "TL": (EDGE_MM, EDGE_MM),
    "TR": (PAGE_W - EDGE_MM - MARKER_MM, EDGE_MM),
    "BR": (PAGE_W - EDGE_MM - MARKER_MM, PAGE_H - EDGE_MM - MARKER_MM),
    "BL": (EDGE_MM, PAGE_H - EDGE_MM - MARKER_MM),
}


def cells(mid):
    n = dictionary.markerSize + 2
    return cv2.aruco.generateImageMarker(dictionary, mid, n) < 128


def main():
    c = canvas.Canvas("marker_sheet_a4.pdf", pagesize=A4)
    c.setTitle("A4 ArUco work mat")
    c.setFillGray(0)
    for key, mid in IDS.items():
        x0, y0 = POS[key]
        m = cells(mid)
        n = m.shape[0]
        cs = MARKER_MM / n
        for i in range(n):
            for j in range(n):
                if m[i, j]:
                    c.rect((x0 + j * cs) * MM, (PAGE_H - (y0 + (i + 1) * cs)) * MM,
                           cs * MM, cs * MM, stroke=0, fill=1)
    # 100 mm check bar between the two bottom markers
    bx = (PAGE_W - 100.0) / 2
    by = PAGE_H - 14.0
    c.setStrokeGray(0)
    c.setLineWidth(0.3)
    c.line(bx * MM, (PAGE_H - by) * MM, (bx + 100) * MM, (PAGE_H - by) * MM)
    for i in range(11):
        h = 2.5 if i % 5 == 0 else 1.5
        c.line((bx + i * 10) * MM, (PAGE_H - by) * MM, (bx + i * 10) * MM, (PAGE_H - by - h) * MM)
    c.setFont("Helvetica", 5.5)
    c.drawString(bx * MM, (PAGE_H - by + 2.0) * MM, "100 mm - check with calipers. Print at 100%.")
    c.showPage()
    c.save()

    params = {
        "dictionary": DICT_NAME,
        "marker_size_mm": MARKER_MM,
        "page_mm": [PAGE_W, PAGE_H],
        "origin": "top-left of the A4 page, x right, y down",
        "markers": {},
    }
    for key, mid in IDS.items():
        x0, y0 = POS[key]
        s = MARKER_MM
        # corners in OpenCV order: top-left, top-right, bottom-right, bottom-left
        params["markers"][str(mid)] = [[x0, y0], [x0 + s, y0], [x0 + s, y0 + s], [x0, y0 + s]]
    cx = [POS["TL"][0] + MARKER_MM / 2, POS["TR"][0] + MARKER_MM / 2]
    cy = [POS["TL"][1] + MARKER_MM / 2, POS["BL"][1] + MARKER_MM / 2]
    params["marker_centre_spacing_mm"] = [cx[1] - cx[0], cy[1] - cy[0]]
    with open("marker_sheet_params.json", "w") as f:
        json.dump(params, f, indent=2)
    print("wrote marker_sheet_a4.pdf; centre spacing (mm) =", params["marker_centre_spacing_mm"])


if __name__ == "__main__":
    main()
