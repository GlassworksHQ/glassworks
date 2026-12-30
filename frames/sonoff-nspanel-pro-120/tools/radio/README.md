# Building the NSPanel Pro 120's radio files

`./build.sh OUT` builds the five radio files, and `python3 pins.py OUT` compares them with the hashes in
[`kiln/assets.lock.json`](../../../../kiln/assets.lock.json). The `nspanel-radio` check does the same. Releases don't build
them: they download the pinned files. What the files do is in [the radio docs](../../docs/radio.md).

## The toolchain

`otbr-agent`, `ot-ctl` and `radio-tool` are linked statically, so the C library and the compiler end up in them. A new version
of either gives another hash. [`toolchain.sh`](toolchain.sh) gets both and checks them:

- **musl 1.2.5-r13, GCC and binutils** come from Alpine's own compiler image, `alpinelinux/build-base`, pinned by digest. It's
  pulled through Google's Docker Hub mirror, then from Docker Hub.
- **The 12 LLVM packages** in [`packages.lock`](packages.lock) come from Alpine 3.22, pinned by version and SHA-256.

The other tools (Bash, Git, CMake, Ninja, Python, `file` and the kernel headers) aren't pinned. The hashes of the finished files check
those.

## When the check is red

- **"SHA-256 mismatch"**, from `pins.py`: a file came out different. If nothing here changed, look for a new version of a tool
  that isn't pinned.
- **"The radio build's toolchain can't be had"**, from `toolchain.sh`: Alpine replaced a package, the image is gone, or the
  network failed. Nothing is wrong with the radio files. The message names the cause: after a network error, run it again. Alpine
  deletes a package as soon as it has a newer one.

A new hash means that a new file would run on the panel. It needs a test on a real NSPanel Pro 120 first.

### If the image is gone

musl r13 can be built again from Alpine's own commit, in about 5 minutes, in the plain Alpine image:

```sh
mkdir -p out && chmod 777 out
docker run --rm --platform linux/arm64 -v "$PWD/out:/out" \
  alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f sh -exc '
commit=ddaf59b84bc6983a37d6e24d2210c2c4791642bb
apk add --no-cache alpine-sdk
mkdir -p /home/buildozer/aports/main && cd /home/buildozer/aports/main
wget -qO- "https://gitlab.alpinelinux.org/alpine/aports/-/archive/$commit/aports-$commit.tar.gz?path=main/musl" | tar xz --strip-components=2
cd musl
abuild-keygen -a -n && cp /root/.abuild/*.pub /etc/apk/keys/
DISTFILES_MIRROR=https://distfiles.alpinelinux.org/distfiles/v3.22 REPODEST=/out abuild -F -d'
```

The files in `out/main/aarch64/musl-dev-1.2.5-r13.apk` are then byte for byte those of Alpine's package. The package itself has
another hash, because it's signed with a throwaway key.

Make an image with it, and build with that one:

```sh
docker build --platform linux/arm64 -t radio-base -f - out <<'EOF'
FROM alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f
COPY main/aarch64/musl-dev-1.2.5-r13.apk /tmp/
RUN apk add --no-cache --allow-untrusted gcc binutils /tmp/musl-dev-1.2.5-r13.apk
EOF
RADIO_IMAGE=radio-base ./build.sh OUT
python3 pins.py OUT
```

GCC and binutils still come from Alpine 3.22, unpinned, so `pins.py` has the last word.
