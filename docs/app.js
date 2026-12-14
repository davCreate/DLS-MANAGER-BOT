(function () {
  const toggle = document.getElementById("navToggle");
  const links = document.getElementById("navLinks");
  if (toggle && links) {
    toggle.addEventListener("click", function () {
      const open = links.classList.toggle("open");
      toggle.setAttribute("aria-expanded", String(open));
    });
    links.querySelectorAll("a").forEach(function (a) {
      a.addEventListener("click", function () {
        links.classList.remove("open");
        toggle.setAttribute("aria-expanded", "false");
      });
    });
  }

  // Fetch the latest published GitHub Release so download links stay up to date automatically.
  fetch("https://api.github.com/repos/davCreate/DLS-MANAGER-BOT/releases/latest", {
    headers: { Accept: "application/vnd.github+json" },
  })
    .then(function (r) { return r.ok ? r.json() : null; })
    .then(function (rel) {
      if (!rel || !rel.assets) return;
      const badge = document.getElementById("latestVersionBadge");
      const meta = document.getElementById("releaseMeta");
      if (badge && rel.tag_name) badge.textContent = "Latest Release: " + rel.tag_name;
      if (meta && rel.tag_name) {
        meta.textContent = "Latest APK release: " + rel.tag_name + " (" + (rel.name || "GitHub Releases") + ")";
      }
      function bind(id, match) {
        const el = document.getElementById(id);
        const asset = rel.assets.find(function (a) { return a.name.endsWith(".apk") && a.name.includes(match); });
        if (el && asset && asset.browser_download_url) {
          el.href = asset.browser_download_url;
          const mb = (asset.size / 1048576).toFixed(1);
          el.textContent = "Download " + match + " (" + mb + " MB)";
        }
      }
      bind("dlArm64", "arm64-v8a");
      bind("dlUniversal", "universal");
      bind("dlX86", "x86_64");
    })
    .catch(function () {
      const meta = document.getElementById("releaseMeta");
      if (meta) meta.textContent = "Direct APK downloads from GitHub Releases (v0.3.5).";
    });
})();
