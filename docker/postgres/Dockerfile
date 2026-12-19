FROM postgres:17-alpine AS build
ARG PGVECTOR_VERSION=0.8.2
ARG PGVECTOR_SHA256=69f4019389af05dc1c9548deb8628e62878e6e207c03907f2b8af2016472cdaa
ARG ALPINE_MIRROR=https://cdn.alpinelinux.org
RUN sed -i "s|https://cdn.alpinelinux.org|${ALPINE_MIRROR}|" /etc/apk/repositories \
 && apk add --no-cache gcc make musl-dev curl ca-certificates \
 && curl -fsSL --retry 3 "https://codeload.github.com/pgvector/pgvector/tar.gz/refs/tags/v${PGVECTOR_VERSION}" -o /tmp/vector.tar.gz \
 && echo "${PGVECTOR_SHA256}  /tmp/vector.tar.gz" | sha256sum -c - \
 && tar -xzf /tmp/vector.tar.gz -C /tmp \
 && cd /tmp/pgvector-${PGVECTOR_VERSION} \
 && make OPTFLAGS="" with_llvm=no \
 && make install with_llvm=no DESTDIR=/out

FROM postgres:17-alpine
COPY --from=build /out/ /
COPY vector.sql /docker-entrypoint-initdb.d/10-vector.sql
