"""Reduce an Overpass 'out center' response to offline points, with ODbL attribution."""
import json
import sys

source = json.load(sys.stdin)
points = []
for item in source['elements']:
    point = item.get('center', item)
    tags = item['tags']
    kind = next(tags[key] for key in ('historic', 'tourism', 'amenity', 'leisure', 'man_made', 'place', 'building') if key in tags)
    points.append([item['type'], item['id'], point['lat'], point['lon'], tags['name'], kind])
json.dump(dict(source='© OpenStreetMap contributors · https://www.openstreetmap.org/copyright',
               timestamp=source['osm3s']['timestamp_osm_base'], points=points),
          sys.stdout, ensure_ascii=False, separators=(',', ':'))
print()
