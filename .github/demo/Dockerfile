# syntax=docker/dockerfile:1@sha256:572cebbc2b15e6f84c077742952674889cb63cd5e9b80abdffcbe587b6f19183

# The contexts atlas, index and sources come from .github/workflows/runbook.yml.
FROM atlas

# Outside /data: the image declares it a volume, and a runtime may mount an empty one over it.
COPY --from=index atlas.db /opt/zpa-atlas-demo/atlas.db
COPY --from=sources . /sources

ENV ZPA_ATLAS_DB=/opt/zpa-atlas-demo/atlas.db
