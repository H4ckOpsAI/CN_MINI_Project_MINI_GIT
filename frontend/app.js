const BASE_URL = "http://localhost:8080";

document.addEventListener("DOMContentLoaded", () => {
  loadFiles();
  document.getElementById("uploadForm").addEventListener("submit", uploadFile);
  document.getElementById("refreshBtn").addEventListener("click", loadFiles);
  document.getElementById("closeModal").addEventListener("click", () => {
    document.getElementById("historyModal").close();
  });
});

async function uploadFile(e) {
  e.preventDefault();

  const fileInput = document.getElementById("fileInput");
  const uploadStatus = document.getElementById("uploadStatus");
  const username = document.getElementById("username").value || "anonymous";
  const message = document.getElementById("commitMessage").value || "";

  if (!fileInput.files.length) {
    alert("Please select a file to upload.");
    return;
  }

  const file = fileInput.files[0];
  const formData = new FormData();
  formData.append("file", file);
  formData.append("username", username);
  formData.append("message", message);

  uploadStatus.textContent = "Uploading...";

  try {
    const res = await fetch(`${BASE_URL}/upload`, { method: "POST", body: formData });
    const text = await res.text();
    uploadStatus.textContent = text.includes("✅") ? text : "Upload failed!";
    fileInput.value = "";
    document.getElementById("commitMessage").value = "";
    loadFiles();
  } catch (err) {
    console.error(err);
    uploadStatus.textContent = "❌ Upload failed. Backend might be offline.";
  }
}

async function loadFiles() {
  const tbody = document.getElementById("filesBody");
  tbody.innerHTML = `<tr><td colspan="5">Loading...</td></tr>`;

  try {
    const res = await fetch(`${BASE_URL}/files`);
    if (!res.ok) throw new Error("Backend not reachable");
    const files = await res.json();

    if (files.length === 0) {
      tbody.innerHTML = `<tr><td colspan="5">No files uploaded yet.</td></tr>`;
      return;
    }

    tbody.innerHTML = "";
    files.sort((a, b) => b.modified.localeCompare(a.modified));
    for (const file of files) {
      const row = document.createElement("tr");
      row.innerHTML = `
        <td>${file.name}</td>
        <td>${file.sizeKB}</td>
        <td>${file.modified}</td>
        <td>v${file.version}</td>
        <td>
          <button class="blue" onclick="downloadFile('${file.name}')">Download</button>
          <button class="green" onclick="restoreVersion('${file.name}', ${file.version - 1})">Restore</button>
          <button class="gray" onclick="showHistory('${file.name}')">History</button>
        </td>
      `;
      tbody.appendChild(row);
    }
  } catch (err) {
    console.error(err);
    tbody.innerHTML = `<tr><td colspan="5">⚠️ Failed to load files (check backend).</td></tr>`;
  }
}

function downloadFile(name) {
  window.open(`${BASE_URL}/download?file=${encodeURIComponent(name)}`, "_blank");
}

function restoreVersion(name, version) {
  if (version < 1) return alert("No previous version available.");
  window.open(`${BASE_URL}/restore?file=${encodeURIComponent(name)}&version=${version}`, "_blank");
}

async function showHistory(name) {
  try {
    const res = await fetch(`${BASE_URL}/commits?file=${encodeURIComponent(name)}`);
    if (!res.ok) return alert("No history found for " + name);
    const commits = await res.json();
    if (!commits || commits.length === 0) return alert("No commits for " + name);

    let html = "";
    commits
      .sort((a, b) => b.version - a.version)
      .forEach((c) => {
        html += `
🔹 <b>Version ${c.version}</b>
User: ${c.user}
Date: ${c.time}
Message: ${c.message}
Hash: ${c.hash}

`;
      });

    document.getElementById("historyText").innerHTML = html;
    document.getElementById("historyModal").showModal();
  } catch (err) {
    console.error(err);
    alert("Failed to fetch commit history.");
  }
}
