//! MIPI-DSI command sender for `/sys/kernel/debug/dri/0/DSI-2/tx_cmd`.

use std::fs::OpenOptions;
use std::io::Write;
use crate::gamma::format_tx_cmd;

pub const TX_CMD_PATH: &str = "/sys/kernel/debug/dri/0/DSI-2/tx_cmd";
pub const TOP_TX_CMD_PATH: &str = "/sys/kernel/debug/dri/0/DSI-1/tx_cmd";

pub fn send_commands(cmds: &[Vec<u8>]) -> Result<(), String> {
    for pkt in cmds {
        let text = format!("{}\n", format_tx_cmd(pkt));
        let mut file = OpenOptions::new()
            .write(true)
            .open(TX_CMD_PATH)
            .map_err(|e| format!("Failed to open {TX_CMD_PATH} (are you root?): {e}"))?;
        file.write_all(text.as_bytes())
            .map_err(|e| format!("Failed writing to {TX_CMD_PATH}: {e}"))?;
    }
    Ok(())
}
