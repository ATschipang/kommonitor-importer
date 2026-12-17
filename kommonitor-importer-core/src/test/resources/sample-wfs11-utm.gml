<?xml version="1.0" encoding="UTF-8"?>
<!-- Synthetic WFS 1.1.0 parcels in ETRS89 / UTM zone 32N. -->
<wfs:FeatureCollection xmlns:wfs="http://www.opengis.net/wfs"
    xmlns:gml="http://www.opengis.net/gml" xmlns:sp="https://sample.example/planning"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xsi:schemaLocation="https://sample.example/planning https://sample.example/planning/schema.xsd http://www.opengis.net/wfs http://schemas.opengis.net/wfs/1.1.0/wfs.xsd">
  <gml:boundedBy><gml:Envelope srsName="EPSG:25832">
    <gml:lowerCorner>500000 5600000</gml:lowerCorner>
    <gml:upperCorner>500330 5600280</gml:upperCorner>
  </gml:Envelope></gml:boundedBy>
  <gml:featureMember>
    <sp:Testgebiet>
      <sp:geom>
        <gml:Polygon srsName="EPSG:25832">
          <gml:exterior><gml:LinearRing>
            <gml:posList srsDimension="2">500000 5600000 500050 5600000 500050 5600030 500000 5600030 500000 5600000</gml:posList>
          </gml:LinearRing></gml:exterior>
        </gml:Polygon>
      </sp:geom>
      <sp:planid>SP-01</sp:planid>
      <sp:name>Lichtgarten</sp:name>
      <sp:stadt>Sample Town</sp:stadt>
      <sp:datum>2040-01-01</sp:datum>
      <sp:stand>100</sp:stand>
      <sp:besch/>
    </sp:Testgebiet>
  </gml:featureMember>
  <gml:featureMember>
    <sp:Testgebiet>
      <sp:geom>
        <gml:Polygon srsName="EPSG:25832">
          <gml:exterior><gml:LinearRing>
            <gml:posList srsDimension="2">500100 5600100 500150 5600100 500150 5600130 500100 5600130 500100 5600100</gml:posList>
          </gml:LinearRing></gml:exterior>
        </gml:Polygon>
      </sp:geom>
      <sp:planid>SP-02</sp:planid>
      <sp:name>Wiesenbogen</sp:name>
      <sp:stadt>Sample Town</sp:stadt>
      <sp:datum>2040-01-02</sp:datum>
      <sp:stand>200</sp:stand>
      <sp:besch/>
    </sp:Testgebiet>
  </gml:featureMember>
  <gml:featureMember>
    <sp:Testgebiet>
      <sp:geom>
        <gml:Polygon srsName="EPSG:25832">
          <gml:exterior><gml:LinearRing>
            <gml:posList srsDimension="2">500200 5600200 500250 5600200 500250 5600230 500200 5600230 500200 5600200</gml:posList>
          </gml:LinearRing></gml:exterior>
        </gml:Polygon>
      </sp:geom>
      <sp:geom>
        <gml:Polygon srsName="EPSG:25832">
          <gml:exterior><gml:LinearRing>
            <gml:posList srsDimension="2">500280 5600250 500330 5600250 500330 5600280 500280 5600280 500280 5600250</gml:posList>
          </gml:LinearRing></gml:exterior>
        </gml:Polygon>
      </sp:geom>
      <sp:planid>SP-03</sp:planid>
      <sp:name>Zwillingsfeld</sp:name>
      <sp:stadt>Sample Town</sp:stadt>
      <sp:datum>2040-01-03</sp:datum>
      <sp:stand>300</sp:stand>
      <sp:besch/>
    </sp:Testgebiet>
  </gml:featureMember>
</wfs:FeatureCollection>
