package com.finvault.gold;

import java.math.BigDecimal;
import java.time.LocalDate;

public class GoldRequest {
    private Long id;
    private Long userId;
    private String personName;
    private LocalDate purchaseDate;
    private BigDecimal purchaseWeightGrams;
    private BigDecimal purchasePricePerGram;
    private BigDecimal purchaseAmount;
    private String purchaseLocation;
    private String purity;
    private String goldType;
    private String transactionType;
    private String itemDescription;
    private String receiptNumber;
    private String sellerGstin;
    private BigDecimal grossWeightGrams;
    private BigDecimal makingCharges;
    private BigDecimal gstAmount;
    private BigDecimal invoiceTotal;
    private String receiptDetailsJson;
    private Integer sourcePageNumber;
    private Integer sourceLineNumber;
    private String entryMethod;
    private String notes;
    private String imageUrl;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public String getPersonName() { return personName; }
    public void setPersonName(String personName) { this.personName = personName; }

    public LocalDate getPurchaseDate() { return purchaseDate; }
    public void setPurchaseDate(LocalDate purchaseDate) { this.purchaseDate = purchaseDate; }

    public BigDecimal getPurchaseWeightGrams() { return purchaseWeightGrams; }
    public void setPurchaseWeightGrams(BigDecimal purchaseWeightGrams) { this.purchaseWeightGrams = purchaseWeightGrams; }

    public BigDecimal getPurchasePricePerGram() { return purchasePricePerGram; }
    public void setPurchasePricePerGram(BigDecimal purchasePricePerGram) { this.purchasePricePerGram = purchasePricePerGram; }

    public BigDecimal getPurchaseAmount() { return purchaseAmount; }
    public void setPurchaseAmount(BigDecimal purchaseAmount) { this.purchaseAmount = purchaseAmount; }

    public String getPurchaseLocation() { return purchaseLocation; }
    public void setPurchaseLocation(String purchaseLocation) { this.purchaseLocation = purchaseLocation; }

    public String getPurity() { return purity; }
    public void setPurity(String purity) { this.purity = purity; }

    public String getGoldType() { return goldType; }
    public void setGoldType(String goldType) { this.goldType = goldType; }

    public String getTransactionType() { return transactionType; }
    public void setTransactionType(String transactionType) { this.transactionType = transactionType; }

    public String getItemDescription() { return itemDescription; }
    public void setItemDescription(String itemDescription) { this.itemDescription = itemDescription; }

    public String getReceiptNumber() { return receiptNumber; }
    public void setReceiptNumber(String receiptNumber) { this.receiptNumber = receiptNumber; }

    public String getSellerGstin() { return sellerGstin; }
    public void setSellerGstin(String sellerGstin) { this.sellerGstin = sellerGstin; }

    public BigDecimal getGrossWeightGrams() { return grossWeightGrams; }
    public void setGrossWeightGrams(BigDecimal grossWeightGrams) { this.grossWeightGrams = grossWeightGrams; }

    public BigDecimal getMakingCharges() { return makingCharges; }
    public void setMakingCharges(BigDecimal makingCharges) { this.makingCharges = makingCharges; }

    public BigDecimal getGstAmount() { return gstAmount; }
    public void setGstAmount(BigDecimal gstAmount) { this.gstAmount = gstAmount; }

    public BigDecimal getInvoiceTotal() { return invoiceTotal; }
    public void setInvoiceTotal(BigDecimal invoiceTotal) { this.invoiceTotal = invoiceTotal; }

    public String getReceiptDetailsJson() { return receiptDetailsJson; }
    public void setReceiptDetailsJson(String receiptDetailsJson) { this.receiptDetailsJson = receiptDetailsJson; }

    public Integer getSourcePageNumber() { return sourcePageNumber; }
    public void setSourcePageNumber(Integer sourcePageNumber) { this.sourcePageNumber = sourcePageNumber; }

    public Integer getSourceLineNumber() { return sourceLineNumber; }
    public void setSourceLineNumber(Integer sourceLineNumber) { this.sourceLineNumber = sourceLineNumber; }

    public String getEntryMethod() { return entryMethod; }
    public void setEntryMethod(String entryMethod) { this.entryMethod = entryMethod; }

    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
}
