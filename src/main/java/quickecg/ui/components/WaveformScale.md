There are two kinds of scaling:
- Paper ("grid") scale. Controls how much fits in 1 unzoomed mm. Scales the data. Does not change the physical size of the grid cells.
- Zoom. Controls overall magnification of the data AND the grid.

Both scales have independent X/Y scale axes.
The grid is always 1mm (small cells) and 5mm (large cell). At zoom 1.0 this should match actual mms on the screen.

PAPER SCALE (mm/sec, mm/mV):
- Controlled in scale settings.
- Three standard predefined values for each axis + custom value.
- Measured in mm/mV (vertical) and mm/s (horizontal)
- Controls how much data fits in 1 unzoomed mm == grid cell capacity. Does not change the grid cell size. At 1.0 zoom each small grid cell should be exactly 1 physical mm, whichever paper scale is selected.
- Scales the DATA, does not scale the grid and the rulers.
- Principally equivalent to choosing "paper speed" on a physical device. No matter the speed paper cells stay 1mm, there's just more or less data in each.

With 25 mm/s one large cell should hold 0.4s of data.


ZOOM SCALE
- Controlled by pinch-zoom (horizontal) and lead autofit (vertical)
- Scales data AND the grid and the rulers.

The grid scales with the zoom. 1 mm becomes larger, the mapping from 1mm to sec/mV stays the same.
Changing grid scale resets the zoom scale to 1.0.

Vertical and horizontal zoom is indepedent: you can have the grid zoomed in such a way that squares become rectangles.
When fitting multiple leads vertically, there's an autoscale mode. The scale used in this case is also zoom-scale: the vertical dimension of the grid scales with this auto-scale-coefficient. This is what controls the Y-zoom.

X-zoom (horizontal): controlled by the user (pinch-zoom).
Y-zoom (vertical): When some leads don't fit on the screen, one of the layout modes is to scale them vertically (zoom factor is shared by all leads). In this case the grid is scaled with the data so this is analogous to pinch-zoom.