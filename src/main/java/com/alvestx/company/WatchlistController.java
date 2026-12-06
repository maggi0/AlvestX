package com.alvestx.company;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class WatchlistController {
    private static final Logger log = LoggerFactory.getLogger(WatchlistController.class);
    private final WatchlistService watchlist;

    public WatchlistController(WatchlistService watchlist) { this.watchlist = watchlist; }

    @GetMapping("/api/watchlist")
    public List<WatchlistService.WatchlistSecurity> list(@RequestParam(defaultValue = "false") boolean activeOnly) {
        return watchlist.list(activeOnly);
    }

    @PostMapping("/api/watchlist")
    public ResponseEntity<?> add(@Valid @RequestBody AddTickerRequest request) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED).body(watchlist.add(request.ticker(), request.exchange()));
        } catch (IllegalArgumentException e) {
            String message = e.getMessage() == null ? "Ticker could not be added" : e.getMessage();
            log.warn("Rejected watchlist ticker {} (exchange {}): {}", request.ticker(), request.exchange(), message);
            return ResponseEntity.unprocessableEntity().body(new ErrorResponse(message));
        }
    }

    @PatchMapping("/api/watchlist/{id}")
    public void active(@PathVariable long id, @Valid @RequestBody ActiveRequest request) {
        try { watchlist.setActive(id, request.active()); }
        catch (WatchlistService.WatchlistNotFoundException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage()); }
    }

    @DeleteMapping("/api/watchlist/{id}")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable long id) {
        try { watchlist.remove(id); }
        catch (WatchlistService.WatchlistNotFoundException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage()); }
    }

    public record AddTickerRequest(@NotBlank @Pattern(regexp = "[A-Za-z0-9.\\-]{1,20}") String ticker,
            @Size(max = 40) String exchange) { }
    public record ActiveRequest(boolean active) { }
    public record ErrorResponse(String message) { }
}
