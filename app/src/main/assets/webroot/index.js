(function () {
  'use strict';

  const fs = require('node:fs'); // Import file system module

  try {
    // process.cwd() fetches the current directory path
    const currentDirectory = process.cwd();
    const files = fs.readdirSync(currentDirectory);

    console.log(files); // Returns an array of file/folder names
  } catch (err) {
    console.error("Error reading directory:", err);
  }

})
